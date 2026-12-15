package pro.veor.notes;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Context;
import android.media.MediaDataSource;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.os.Bundle;
import java.io.*;
import java.nio.ByteBuffer;
import java.security.*;
import java.security.spec.ECGenParameterSpec;
import java.util.*;
import pro.veor.notes.cloudlab.*;

/** Android's actual MP4 extractor, one disposable process, no network permission. */
public final class SpaceCloudMediaAndroidTest extends Instrumentation {
    private static final String VAULT="88998899889988998899889988998899";
    private static final String PHONE="22112211221122112211221122112211";
    private static final String FILE="fixture_video";
    private static final long MIB=1024L*1024L;
    private static void require(boolean passed,String failure){if(!passed)throw new AssertionError(failure);}
    @Override public void onCreate(Bundle args){super.onCreate(args);start();}
    @Override public void onStart(){
        Bundle out=new Bundle();
        try{
            proof();
            out.putString("stream","\nPASS Android MediaExtractor first sample and seek after original removed and bounded writer restart\n");
            finish(Activity.RESULT_OK,out);
        }catch(Throwable failure){
            out.putString("stream","\nFAIL Android cloud media: "+failure+"\n");
            finish(Activity.RESULT_CANCELED,out);
        }
    }

    private static final class TestStore implements PackedFiles.Store,CloudIndex.Store {
        private final Map<String,byte[]> encrypted=new HashMap<>();
        boolean writer=true;
        boolean online=true;
        CloudLedger quota;
        long delivered;
        @Override public synchronized byte[] get(String object,int max)throws IOException{
            byte[] present=encrypted.get(object);
            if(!online||present!=null&&present.length>max)throw new IOException("Synthetic GET bound");
            if(present==null)return null;
            if(!writer)delivered+=present.length;
            return present.clone();
        }
        @Override public synchronized byte[] range(String object,long offset,int count,long total)throws IOException{
            byte[] present=encrypted.get(object);
            if(!online||present==null||present.length!=total||offset<0||count<=0||offset+count>total)
                throw new IOException("Synthetic Range bound");
            if(!writer)delivered+=count;
            return Arrays.copyOfRange(present,(int)offset,(int)offset+count);
        }
        @Override public synchronized void put(String object,byte[] ciphertext)throws IOException{
            if(!online||!writer||quota==null)throw new IOException("Viewer cannot write");
            quota.reserve(object,ciphertext.length);
            byte[] old=encrypted.putIfAbsent(object,ciphertext.clone());
            if(old!=null&&!Arrays.equals(old,ciphertext))throw new IOException("Unexpected replacement");
        }
        @Override public synchronized List<String> list(String prefix,int max)throws IOException{
            if(!online)throw new IOException("No synthetic internet");
            List<String> match=new ArrayList<>();
            for(String key:encrypted.keySet())if(key.startsWith(prefix)){
                if(match.size()>=max)throw new IOException("Synthetic list bound");
                match.add(key);
            }
            return match;
        }
    }

    private void proof()throws Exception{
        Context c=getTargetContext();
        require("pro.veor.notes.cloudmediafixture".equals(c.getPackageName()),"not a disposable fixture");
        require(c.checkSelfPermission(android.Manifest.permission.INTERNET)!=0,"fixture must not have internet");
        final byte[] seed=new byte[32];new SecureRandom().nextBytes(seed);
        final TestStore store=new TestStore();
        final File original=new File(c.getCacheDir(),"fixture-writer-original.mp4");
        try {
            try(InputStream asset=c.getAssets().open("SpaceFixtureTail.mp4");FileOutputStream out=new FileOutputStream(original)){
                byte[] chunk=new byte[128*1024];
                for(int n;(n=asset.read(chunk))!=-1;)out.write(chunk,0,n);
            }
            final long size=original.length();
            require(size>=64*MIB&&size<120*MIB,"large fixture missing or too large");
            PackedFiles.Source writerSource=new PackedFiles.Source(){
                @Override public InputStream open()throws IOException{return new FileInputStream(original);}
                @Override public byte[] read(long offset,int count)throws IOException{
                    try(RandomAccessFile r=new RandomAccessFile(original,"r")){
                        r.seek(offset);byte[] result=new byte[count];r.readFully(result);return result;
                    }
                }
            };
            KeyPairGenerator generator=KeyPairGenerator.getInstance("EC");
            generator.initialize(new ECGenParameterSpec("secp256r1"));
            KeyPair signing=generator.generateKeyPair();
            KeyPair administrator=generator.generateKeyPair();
            long quota=256*MIB;
            byte[] roster=CloudRoster.sign(VAULT,1,quota,Collections.singletonList(
                new CloudRoster.Member(PHONE,"Fixture source",signing.getPublic(),quota)),administrator.getPrivate());
            CloudRoster.Verified trust=CloudRoster.verify(VAULT,1,administrator.getPublic(),roster);
            File custody=new File(c.getNoBackupFilesDir(),"fixture-writer");
            require(custody.mkdirs(),"fixture already touched");
            File ledgerPath=new File(custody,"budget.bin");
            File milestones=new File(custody,"heads.bin"),queue=new File(custody,"queue");
            CloudWriter.Result published=null;
            CloudBatch.FileEntry entry=new CloudBatch.FileEntry(FILE,"Большое видео.mp4","video/mp4","DCIM/Камера",size,42);
            for(int turn=0;turn<16;turn++){
                // Fresh Android-side workers exercise directory fsync, atomic receipt
                // writes and independent ledger acquisition at each work boundary.
                try(CloudLedger ledger=new CloudLedger(ledgerPath,quota,turn==0)){
                    store.quota=ledger;
                    CloudWriter writer=new CloudWriter(queue.toPath(),PHONE,signing,trust,seed,new PackedFiles(VAULT,seed,store),
                       new CloudIndex(VAULT,seed,store),CloudMilestones.admitted(milestones.toPath(),trust,turn==0));
                    CloudWriter.Result work=writer.step(Collections.singletonList(entry),id->writerSource,1,2,()->true,()->true);
                    if(work.complete){published=work;break;}
                    require(store.list("space-v1/"+VAULT+"/catalog/",16).isEmpty(),"incomplete job published");
                }finally{store.quota=null;}
            }
            require(published!=null&&published.verified!=null&&published.verified.rows.size()==1,"bounded Android writer did not finish");
            require(original.delete()&&!original.exists(),"synthetic writer original still accessible");
            store.writer=false;

            // Restore this viewer from the owner's trusted signer only. No local note data,
            // previously cached copy, online peer or outbound credentials are present.
            CloudIndex incoming=new CloudIndex(VAULT,seed,store);
            CloudIndex.Checkpoint expected=new CloudIndex.Checkpoint(published.verified.sequence,published.verified.object);
            CloudIndex.Head newest=incoming.latest(PHONE,signing.getPublic(),expected,()->true);
            require(newest.rows.size()==1,"missing restored catalog");
            CloudIndex.Row restored=newest.rows.get(0);
            PackedFiles reader=new PackedFiles(VAULT,seed,store);
            PackedFiles.FileVersion version=reader.decode(incoming.readDescriptor(restored,()->true));
            SpaceCloudCatalog.Read remote=new SpaceCloudCatalog.Read(){
                @Override public String token(){return "synthetic:"+version.sha256();}
                @Override public boolean current(){return true;}
                @Override public boolean online(){return store.online;}
                @Override public byte[] expectedHash(){
                    String s=version.sha256();byte[] bytes=new byte[s.length()/2];
                    for(int i=0;i<bytes.length;i++)bytes[i]=(byte)Integer.parseInt(s.substring(i*2,i*2+2),16);
                    return bytes;
                }
                @Override public byte[] read(long offset,int count)throws IOException{
                    return reader.read(version,offset,count,this::online);
                }
            };
            SpaceHub hub=SpaceHub.get(c);
            hub.change(SpaceCode.fresh());
            SpaceFile row=SpaceFile.cloud(restored.id,PHONE,restored.name,restored.mime,restored.path,restored.size,restored.date,false,remote);
            hub.cloud.publish(new Object(),Collections.singletonList(row),Collections.singletonMap(PHONE,"Fixture source off"));
            SpaceFile shown=hub.lookup(PHONE,FILE);
            require(shown!=null&&!shown.local&&!hub.cached(shown)&&!hub.online(PHONE)&&hub.available(shown),"cloud-only route not admitted");
            final long baseline=store.delivered;
            ByteBuffer packet=ByteBuffer.allocate(1024*1024);
            try(MediaDataSource source=shown.source(c)){
                MediaExtractor extractor=new MediaExtractor();
                try{
                    extractor.setDataSource(source);
                    long duration=0;
                    for(int i=0;i<extractor.getTrackCount();i++){
                        MediaFormat format=extractor.getTrackFormat(i);
                        String mime=format.getString(MediaFormat.KEY_MIME);
                        if(mime!=null&&mime.startsWith("video/")){
                            extractor.selectTrack(i);
                            duration=format.getLong(MediaFormat.KEY_DURATION);
                            break;
                        }
                    }
                    require(duration>10_000_000L,"could not load actual MP4 video track");
                    require(extractor.readSampleData(packet,0)>0,"initial video sample missing");
                    long target=Math.max(0,duration-3_000_000L);
                    extractor.seekTo(target,MediaExtractor.SEEK_TO_PREVIOUS_SYNC);
                    require(extractor.getSampleTime()>target-2_000_000L,"seek was not near tail");
                    packet.clear();
                    require(extractor.readSampleData(packet,0)>0,"seek sample missing");
                }finally{extractor.release();}
            }
            final long egress=store.delivered-baseline;
            require(egress>0&&egress<=16*MIB,"full asset fetched on preview/seek: "+egress);
            System.out.println("Android MP4 fixture bytes="+size+" initial+seek ciphertext bytes="+egress);
            store.online=false;
            require(!hub.available(shown),"no internet incorrectly marked as available");
        }finally{
            original.delete();
            Arrays.fill(seed,(byte)0);
        }
    }
}
