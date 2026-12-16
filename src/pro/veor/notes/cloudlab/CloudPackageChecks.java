package pro.veor.notes.cloudlab;

import java.io.*;
import java.security.*;
import java.util.*;
import java.util.function.BooleanSupplier;
import static pro.veor.notes.cloudlab.CloudPackages.require;
import static pro.veor.notes.cloudlab.CloudIndex.guard;
import static pro.veor.notes.cloudlab.PackedFiles.*;

/** Positive device-signed comparisons, valid only within one unchanged,
 * unfinished full census. A digest or metadata row alone is not a receipt. */
final class CloudPackageChecks implements AutoCloseable {
    private final CloudOutbox journal;
    private final KeyPair signer;
    private final String run;
    private static final int PAGE=128;
    private final byte[][] rows=new byte[PAGE][32];
    private int page=-1;
    private boolean dirty;

    CloudPackageChecks(CloudOutbox journal,KeyPair signer,String census)throws IOException{
        this.journal=journal;this.signer=signer;
        byte[] nonce=journal.load("scan-work");
        if(nonce==null){nonce=new byte[32];new SecureRandom().nextBytes(nonce);journal.save("scan-work",nonce);}
        require(nonce.length==32);
        run=hex(hash(text("mixed-source-check-v3/"+census+"/"+hex(nonce))));
    }
    private void select(int next)throws IOException{
        if(next==page)return;
        close();page=next;
        for(byte[] row:rows)Arrays.fill(row,(byte)0);
        byte[] wire=journal.load("checked-"+page);if(wire==null)return;
        byte[] verified=PackageWire.verify(wire,signer.getPublic());
        try(DataInputStream in=new DataInputStream(new ByteArrayInputStream(verified))){
            if(!run.equals(in.readUTF()))return;
            require(page==in.readInt());for(byte[] row:rows)in.readFully(row);require(in.read()==-1);
        }
    }
    boolean known(int index,byte[] stamp)throws IOException{
        select(index/PAGE);return MessageDigest.isEqual(rows[index%PAGE],stamp);
    }
    void verify(int index,byte[] stamp,byte[] expected,PackedFiles.Source src,long size,BooleanSupplier live)throws IOException{
        select(index/PAGE);
        String scope=run+"/"+index+"/"+hex(stamp);
        CheckpointSha256 digest=new CheckpointSha256();long at=0;
        byte[] saved=journal.load("scan");
        if(saved!=null)try(DataInputStream in=new DataInputStream(new ByteArrayInputStream(PackageWire.verify(saved,signer.getPublic())))){
            if(scope.equals(in.readUTF())){
                at=in.readLong();require(at>0&&at<size&&at%BLOCK==0);
                digest=CheckpointSha256.load(in,at);require(in.read()==-1);
            }
        }
        while(at<size){
            guard(live);int n=(int)Math.min(BLOCK,size-at);byte[] plain=src.read(at,n);
            try{guard(live);require(plain!=null&&plain.length==n);digest.update(plain);}
            finally{if(plain!=null)Arrays.fill(plain,(byte)0);}
            at+=n;
            if(at<size&&at%(8L*BLOCK)==0){
                long offset=at;CheckpointSha256 exact=digest;
                journal.save("scan",PackageWire.sign(PackageWire.wire(out->{
                    out.writeUTF(scope);out.writeLong(offset);exact.save(out);
                }),signer.getPrivate()));
            }
        }
        guard(live);require(MessageDigest.isEqual(expected,digest.finish()));
        rows[index%PAGE]=stamp.clone();dirty=true;
    }
    @Override public void close()throws IOException{
        if(!dirty)return;
        byte[] raw=PackageWire.wire(out->{
            out.writeUTF(run);out.writeInt(page);for(byte[] row:rows)out.write(row);
        });
        journal.save("checked-"+page,PackageWire.sign(raw,signer.getPrivate()));dirty=false;
    }
    static void complete(CloudOutbox journal)throws IOException{
        journal.remove("scan-work");journal.remove("scan"); // all prior pages now untrusted
    }
}
