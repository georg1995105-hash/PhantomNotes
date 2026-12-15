package pro.veor.notes.cloudlab;

import java.io.*;
import java.util.*;
import java.security.*;

/** Differential test against standard SHA-256, including padding/checkpoint boundaries. */
public final class CheckpointDigestOracleTest {
    private static CheckpointSha256 restored(CheckpointSha256 hash,long length)throws Exception{
        ByteArrayOutputStream bytes=new ByteArrayOutputStream();
        hash.save(new DataOutputStream(bytes));
        byte[] state=bytes.toByteArray();
        try{
            CheckpointSha256.load(new DataInputStream(new ByteArrayInputStream(state)),length+64);
            throw new AssertionError("incorrect checkpoint offset accepted");
        }catch(IOException expected){}
        return CheckpointSha256.load(new DataInputStream(new ByteArrayInputStream(state)),length);
    }

    public static void main(String[] args)throws Exception{
        MessageDigest oracle=MessageDigest.getInstance("SHA-256");
        Random random=new Random(774342);
        for(int length=0;length<=4096;length++){
            byte[] plain=new byte[length];random.nextBytes(plain);
            CheckpointSha256 resumed=new CheckpointSha256();
            int checkpoint=64*(length/128);
            int first=checkpoint/3;
            resumed.update(Arrays.copyOfRange(plain,0,first));
            resumed.update(Arrays.copyOfRange(plain,first,checkpoint));
            resumed=restored(resumed,checkpoint);
            resumed.update(Arrays.copyOfRange(plain,checkpoint,length));
            if(!Arrays.equals(resumed.finish(),oracle.digest(plain)))
                throw new AssertionError("incorrect digest length "+length);
        }
        CheckpointSha256 resumed=new CheckpointSha256();
        for(int part=0;part<71;part++){
            byte[] bytes=new byte[1<<20];
            random.nextBytes(bytes);resumed.update(bytes);oracle.update(bytes);
            if(part%3==0)resumed=restored(resumed,(long)(part+1)*bytes.length);
        }
        if(!Arrays.equals(resumed.finish(),oracle.digest()))throw new AssertionError("71 MiB stream mismatch");
        System.out.println("PASS checkpointed SHA-256 vs JCA, 4097 short sizes and 71 MiB resumed, wrong offsets rejected");
    }
}
