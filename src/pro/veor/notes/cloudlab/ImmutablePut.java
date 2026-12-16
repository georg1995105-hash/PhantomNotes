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
    /** Optional exact-object accounting, never an alternative to readback. */
    interface Reservation {void reserve(String key,int bytes)throws IOException;}
    static Admission accounting(Object store,String key,int bytes){
        return present->{if(store instanceof Reservation)((Reservation)store).reserve(key,bytes);};
    }
    interface Admission {void check(boolean exactPresent)throws IOException;}

    static void admit(String key,byte[] exact,Read read,Write write,BooleanSupplier live)throws IOException{
        admit(key,exact,read,write,live,present->{});
    }

    /** Local proof and reserve before adoption/create; a positive exact retry
     * need not hold a signing key. Existing callers retain the same sequence. */
    static void admit(String key,byte[] exact,Read read,Write write,BooleanSupplier live,Admission local)throws IOException{
        guard(live);
        byte[] old=read.get(key,exact.length);
        guard(live);
        if(old!=null){
            test(MessageDigest.isEqual(exact,old),"Conflicting immutable object");
            local.check(true);guard(live);
            return;
        }

        local.check(false);guard(live);
        S3Https.Status collision=null;
        try{write.put(key,exact);}
        catch(S3Https.Status rejected){
            // A protected bucket may report already-existing as access denied.
            // 401, canceled scope and other transport errors are not collisions.
            if(rejected.code!=403&&rejected.code!=409&&rejected.code!=412)throw rejected;
            collision=rejected;
        }
        try{
            guard(live);
            byte[] stored=read.get(key,exact.length);
            guard(live);
            test(stored!=null&&MessageDigest.isEqual(exact,stored),"Immutable object was not confirmed");
            guard(live);
        }catch(IOException unreadable){
            if(collision==null||unreadable instanceof InterruptedIOException||CloudTransport.invalidAccess(unreadable))
                throw unreadable;
            guard(live);
            throw collision; // An unverified object never masks the original denial.
        }
    }

    private ImmutablePut(){}
}
