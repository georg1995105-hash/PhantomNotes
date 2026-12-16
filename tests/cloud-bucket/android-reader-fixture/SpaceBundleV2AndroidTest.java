package pro.veor.notes;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.media.MediaDataSource;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.os.Bundle;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.Collections;
import java.util.concurrent.atomic.AtomicBoolean;
import pro.veor.notes.cloudlab.BundleRangesV2Test;

/** Disposable no-INTERNET package. No integration with the installed Notes app. */
public final class SpaceBundleV2AndroidTest extends Instrumentation {
    private String phase;
    @Override public void onCreate(Bundle args){
        super.onCreate(args);phase=args==null?"":args.getString("phase","");start();
    }
    private static void must(boolean ok,String message){if(!ok)throw new AssertionError(message);}
    @Override public void onStart(){
        Bundle out=new Bundle();
        byte[] expected=null,selected=null;
        try{
            Context c=getTargetContext();
            must("pro.veor.notes.bundlev2fixture".equals(c.getPackageName()),"Not the disposable APK");
            must(c.checkSelfPermission(android.Manifest.permission.INTERNET)!=0,"Fixture can access Internet");
            must((c.getApplicationInfo().flags&ApplicationInfo.FLAG_ALLOW_BACKUP)==0,"Fixture backups enabled");
            expected=fixtureMedia(c);
            Path root=c.getNoBackupFilesDir().toPath().resolve("isolated-bundle-v2");
            Path pid=root.resolve("prepare-pid");
            String marker;
            if(phase.equals("prepare")){
                must(!Files.exists(root),"Fixture state already exists");
                BundleRangesV2Test.androidPrepare(root,expected);
                try(FileOutputStream file=new FileOutputStream(pid.toFile()); DataOutputStream state=new DataOutputStream(file)){
                    state.writeInt(android.os.Process.myPid());state.flush();file.getFD().sync();
                }
                marker="PASS V2 prepare: accepted staged pack, no exposed head";
            }else if(phase.equals("resume")){
                try(DataInputStream state=new DataInputStream(Files.newInputStream(pid))){
                    must(state.readInt()!=android.os.Process.myPid()&&state.read()==-1,"Resume did not change processes");
                }
                byte[] witness=expected;
                selected=BundleRangesV2Test.androidResume(root,expected,member->verifyMember(c,member,witness));
                must(Arrays.equals(expected,selected),"Selected cloud clip differs");
                marker="PASS V2 restart: exact bounded frames, Android media seek, isolated legacy read";
            }else if(phase.equals("writer-crash")){
                Path writerRoot=c.getNoBackupFilesDir().toPath().resolve("isolated-bundle-v2-writer");
                int process=android.os.Process.myPid();
                BundleRangesV2Test.androidWriterCrash(writerRoot,expected,process,()->{
                    android.os.Process.killProcess(process); // The only process this fixture ever signals is itself.
                    android.os.SystemClock.sleep(10_000);
                });
                throw new AssertionError("Expected fixture process termination");
            }else if(phase.equals("writer-resume")){
                Path writerRoot=c.getNoBackupFilesDir().toPath().resolve("isolated-bundle-v2-writer");
                byte[] witness=expected;
                BundleRangesV2Test.androidWriterResume(writerRoot,expected,android.os.Process.myPid(),
                    member->verifyMember(c,member,witness));
                marker="PASS V2 durable Android writer: exact acknowledged root, native media, append, V1 witness intact";
            }else if(phase.equals("composite-crash")){
                Path compositeRoot=c.getNoBackupFilesDir().toPath().resolve("isolated-bundle-v2-composite");
                int process=android.os.Process.myPid();
                BundleRangesV2Test.androidCompositeCrash(compositeRoot,expected,process,()->{
                    android.os.Process.killProcess(process); // Only this disposable fixture's own PID.
                    android.os.SystemClock.sleep(10_000);
                });
                throw new AssertionError("Expected fixture process termination");
            }else if(phase.equals("composite-resume")){
                Path compositeRoot=c.getNoBackupFilesDir().toPath().resolve("isolated-bundle-v2-composite");
                byte[] witness=expected;
                BundleRangesV2Test.androidCompositeResume(compositeRoot,expected,android.os.Process.myPid(),
                    member->verifyMember(c,member,witness));
                marker="PASS V2 composite Android restart: exact ACK without PUT, targeted SpaceFile, previous pin and V1 intact";
            }else throw new IllegalArgumentException("Expected explicit fixture phase");
            out.putString("stream","\n"+marker+"\n");finish(Activity.RESULT_OK,out);
        }catch(Throwable failure){
            out.putString("stream","\nFAIL Android V2 fixture: "+failure+"\n");
            finish(Activity.RESULT_CANCELED,out);
        }finally{
            if(expected!=null)Arrays.fill(expected,(byte)0);
            if(selected!=null)Arrays.fill(selected,(byte)0);
        }
    }
    private static byte[] fixtureMedia(Context c)throws IOException{
        try(InputStream asset=c.getAssets().open("bundle-fixture.mp4");
            ByteArrayOutputStream body=new ByteArrayOutputStream()){
            byte[] buf=new byte[4096];
            for(int n;(n=asset.read(buf))!=-1;){
                if(n==0||body.size()+n>128*1024)throw new IOException("Media outside one bounded frame");
                body.write(buf,0,n);
            }
            return body.toByteArray();
        }
    }
    private static void verifyMember(Context context,BundleRangesV2Test.BoundFixtureMember fixture,byte[] expected)throws Exception{
        AtomicBoolean current=new AtomicBoolean(true);
        AtomicBoolean online=new AtomicBoolean(true);
        String id=fixture.member().id(),author=fixture.member().author();
        SpaceBundleMemberRead route=new SpaceBundleMemberRead(fixture.member(),"synthetic-1",current::get,online::get,fixture::open);
        SpaceFile row=SpaceFile.cloud(id,author,"fixture.mp4","video/mp4","Download",fixture.member().size(),0,false,route);
        SpaceHub hub=SpaceHub.get(context);
        hub.cloud.publish("fixture",Collections.singletonList(row),Collections.singletonMap(author,"Offline source"));
        int ranges=fixture.ranges(),whole=fixture.fullPackGets();
        long bytes=fixture.rangeBytes();
        byte[] expectedHash=MessageDigest.getInstance("SHA-256").digest(expected);
        must(hub.cloud.lookup(author,id)==row&&!row.online&&Arrays.equals(route.expectedHash(),expectedHash),
            "Fixture should be available from cloud independently of its source");
        // The native extractor is allowed to close its MediaDataSource on release.
        try(MediaDataSource selected=row.source(context)){seekMedia(selected);}
        must(fixture.ranges()==ranges+1&&fixture.rangeBytes()==bytes+expected.length+16L&&fixture.fullPackGets()==whole,
            "Media seek/cache did not use one exact frame");
        try(MediaDataSource selected=row.source(context)){
            byte[] tail=new byte[19];int n=selected.readAt(expected.length-tail.length,tail,0,tail.length);
            must(n==tail.length&&Arrays.equals(tail,Arrays.copyOfRange(expected,expected.length-tail.length,expected.length)),
                "Source returned wrong media tail");
            must(selected.readAt(expected.length,tail,0,1)==-1,"Media EOF mismatch");
            current.set(false);
            expectDenied(()->selected.readAt(0,tail,0,1)); // Already cached media page may no longer escape.
            expectDenied(route::expectedHash);
        }
        must(fixture.ranges()==ranges+2,"Cache/EOF/revocation attempted another Range");
        current.set(true);
        SpaceBundleV2AdapterProbe.verify(fixture,expected);
        online.set(false);expectDenied(route::open);online.set(true);
        try(InputStream export=row.stream(context);ByteArrayOutputStream body=new ByteArrayOutputStream()){
            byte[] chunk=new byte[128];
            for(int count;(count=export.read(chunk))!=-1;)body.write(chunk,0,count);
            must(Arrays.equals(body.toByteArray(),expected),"Streamed export differed from authenticated original");
        }
        hub.cloud.clear("fixture");
        must(fixture.fullPackGets()==whole,"Full-pack fallback");
    }
    private interface Checked {Object read()throws IOException;}
    private static void expectDenied(Checked action)throws IOException{
        try{action.read();throw new AssertionError("Reader lease bypass");}catch(IOException expected){}
    }
    private static void seekMedia(MediaDataSource selected) throws Exception{
        MediaExtractor extractor=new MediaExtractor();
        try{
            extractor.setDataSource(selected);int track=-1;
            for(int i=0;i<extractor.getTrackCount();i++){
                String mime=extractor.getTrackFormat(i).getString(MediaFormat.KEY_MIME);
                if(mime!=null&&mime.startsWith("video/")){track=i;break;}
            }
            must(track>=0,"No synthetic video track");extractor.selectTrack(track);
            ByteBuffer sample=ByteBuffer.allocate(128*1024);
            must(extractor.readSampleData(sample,0)>0&&extractor.getSampleTime()>=0,"First media sample absent");
            extractor.seekTo(1_500_000L,MediaExtractor.SEEK_TO_CLOSEST_SYNC);
            must(extractor.getSampleTime()>=1_000_000L&&extractor.readSampleData(sample,0)>0,"Selected MP4 seek failed");
        }finally{extractor.release();}
    }
}
