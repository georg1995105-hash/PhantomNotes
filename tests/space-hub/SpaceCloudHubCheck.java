package pro.veor.notes;

import android.content.Context;
import android.media.MediaDataSource;
import java.io.*;
import java.util.*;
import java.security.*;

/** Real SpaceHub entry points, mock Android and authorized synthetic bytes. */
final class SpaceCloudHubCheck {
    private static final String SRC="aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa";
    private static final String KEY="test_file";
    private static final Object SCOPE=new Object();
    private static final byte[] original=new byte[2*1024*1024+337];
    private static final class Verified implements SpaceCloudCatalog.Read {
        final String version;
        final byte[] asset;
        boolean net=true,allowed=true;
        int reads;
        Verified(String version,byte[] content){this.version=version;this.asset=content;}
        public String token(){return version;}
        public boolean current(){return allowed;}
        public boolean online(){return net;}
        public byte[] expectedHash()throws IOException {
            try{return MessageDigest.getInstance("SHA-256").digest(asset);}
            catch(NoSuchAlgorithmException e){throw new AssertionError();}
        }
        public byte[] read(long offset,int count)throws IOException{
            if(!net||!allowed||offset<0||offset+count>asset.length)throw new IOException();
            reads++;return Arrays.copyOfRange(asset,(int)offset,(int)offset+count);
        }
    }
    private static SpaceFile row(Verified v){
        return SpaceFile.cloud(KEY,SRC,"Synthetic.mp4","video/mp4","DCIM/Camera",v.asset.length,42,false,v);
    }
    static void test()throws Exception{
        new Random(7).nextBytes(original);
        Context fresh=new Context();SpaceHub receiver=SpaceHub.get(fresh);
        receiver.change(SpaceCode.fresh());
        Verified auth=new Verified("vault/epoch/one",original);
        Map<String,String> labels=Collections.singletonMap(SRC,"Source");
        receiver.cloud.publish(SCOPE,Collections.singletonList(row(auth)),labels);
        SpaceFile first=receiver.lookup(SRC,KEY);
        assert receiver.current(first)&&receiver.available(first)&&receiver.files().size()==1;
        assert !first.online&&!receiver.online(SRC)&&!receiver.cached(first)&&!first.local&&first.uri==null;
        assert receiver.devices().containsKey(SRC)&&receiver.availability(first).equals("В облаке");
        assert receiver.manage(first,3,"",receiver.code())==5;
        assert receiver.prepare(first)==first&&receiver.offlineFiles().isEmpty();
        try(MediaDataSource media=first.source(fresh)){
            byte[] target=new byte[256*1024];
            for(int i=0;i<4;i++){assert media.readAt(i*target.length,target,0,target.length)==target.length;}
            assert auth.reads==1 : "I/O amplification";
            int at=original.length-12;
            assert media.readAt(at,target,0,12)==12;
            assert Arrays.equals(Arrays.copyOf(target,12),Arrays.copyOfRange(original,at,at+12));
            assert auth.reads==2;
            receiver.cloud.publish(SCOPE,Collections.singletonList(row(new Verified(auth.token(),original))),labels);
            assert receiver.current(first); // Identity preserved after unchanged network refresh.
            auth.net=false;
            assert !receiver.available(first)&&receiver.availability(first).contains("нужен интернет");
            denied(()->media.readAt(0,target,0,16)); // Previously buffered blocks cannot bypass a paused gate.
            auth.net=true;
            byte[] changed=original.clone();changed[0]^=1;
            receiver.cloud.publish(SCOPE,Collections.singletonList(row(new Verified("vault/epoch/two",changed))),labels);
            assert !receiver.current(first);denied(()->media.readAt(0,target,0,12));
        }
        SpaceFile changed=receiver.lookup(SRC,KEY);
        assert !SpaceUiCatalog.versionKey(changed).equals(SpaceUiCatalog.versionKey(first));
        assert receiver.current(changed);
        assert receiver.prepare(changed)==changed;
        ByteArrayOutputStream copy=new ByteArrayOutputStream();
        try(InputStream in=changed.stream(fresh)){SpaceFiles.copy(in,copy,changed.size);}
        assert Arrays.equals(receiver.expectedHash(changed),MessageDigest.getInstance("SHA-256").digest(copy.toByteArray()));
        receiver.change(SpaceCode.fresh());
        assert receiver.lookup(SRC,KEY)==null&&!receiver.current(changed)&&receiver.files().isEmpty();
        System.out.println("PASS clean SpaceHub lookup/current/available/read/stream, range page amortization, refresh stability, read-only and group revocation");
    }
    @FunctionalInterface interface Operation{void run()throws IOException;}
    static void denied(Operation x)throws IOException{try{x.run();}catch(IOException no){return;}throw new AssertionError("Unexpected read");}
    public static void main(String[] args){try{test();System.exit(0);}catch(Throwable e){e.printStackTrace();System.exit(1);}}
}
