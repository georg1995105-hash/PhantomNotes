package pro.veor.notes.cloudlab;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.security.MessageDigest;
import java.util.function.BooleanSupplier;
import static pro.veor.notes.cloudlab.CloudIndex.guard;
import static pro.veor.notes.cloudlab.PackedFiles.test;

/** Confirm a content-addressed PUT without ever trying an overwrite twice. */
final class ImmutablePut {
    interface Read {byte[] get(String key,int max)throws IOException;}
    interface Write {void put(String key,byte[] encrypted)throws IOException;}

    static void admit(String key,byte[] exact,Read read,Write write,BooleanSupplier live)throws IOException{
        admit(key,exact,read,write,live,live);
    }
    static boolean admit(String key,byte[] exact,Read read,Write write,BooleanSupplier start,BooleanSupplier active)throws IOException{
        guard(start);
        byte[] old=read.get(key,exact.length);
        guard(active);
        if(old!=null){
            test(MessageDigest.isEqual(exact,old),"Conflicting immutable object");
            guard(active);
            return false; // A prior exact object is reuse, not a confirmed write.
        }

        guard(start);
        S3Https.Status collision=null;
        try{write.put(key,exact);}
        catch(S3Https.Timeout timed){
            // A lost response does not imply a failed create. If the lease has
            // room, probe the same address once; never send a second PUT here.
            if(Thread.currentThread().isInterrupted()||!start.getAsBoolean())throw timed;
            byte[] stored=read.get(key,exact.length);
            guard(active);
            if(stored==null)throw timed;
            test(MessageDigest.isEqual(exact,stored),"Conflicting immutable object");
            return false; // Exact recovery does not prove which client wrote it.
        }
        catch(S3Https.Status rejected){
            // A protected bucket may report already-existing as access denied.
            // 401, canceled scope and other transport errors are not collisions.
            if(rejected.code!=403&&rejected.code!=409&&rejected.code!=412)throw rejected;
            collision=rejected;
        }
        try{
            guard(start);
            byte[] stored=read.get(key,exact.length);
            // Once received, exact readback can finish inside the hard lease,
            // even if the cutoff for opening another HTTPS request has passed.
            guard(active);
            test(stored!=null&&MessageDigest.isEqual(exact,stored),"Immutable object was not confirmed");
            guard(active);
        }catch(IOException unreadable){
            if(collision==null||unreadable instanceof InterruptedIOException||CloudTransport.invalidAccess(unreadable))
                throw unreadable;
            guard(active);
            throw collision; // An unverified object never masks the original denial.
        }
        return collision==null;
    }

    private ImmutablePut(){}
}
