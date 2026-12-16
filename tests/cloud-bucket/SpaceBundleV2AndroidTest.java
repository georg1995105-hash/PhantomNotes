package pro.veor.notes.cloudlab;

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
import java.util.Arrays;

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
                selected=BundleRangesV2Test.androidResume(root,expected);
                must(Arrays.equals(expected,selected),"Selected cloud clip differs");
                seekMedia(selected);
                marker="PASS V2 restart: exact bounded frames, Android media seek, isolated legacy read";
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
    private static void seekMedia(byte[] verified) throws Exception{
        final int[] reads={0,0};
        try(MediaDataSource selected=new MediaDataSource(){
            private boolean closed;
            @Override public int readAt(long position,byte[] buffer,int offset,int size)throws IOException{
                if(closed||position<0||offset<0||size<0||offset>buffer.length-size)
                    throw new IOException("Out of range or closed media source");
                if(size==0)return 0;
                if(position>=verified.length)return -1;
                int count=(int)Math.min(size,verified.length-position);
                reads[0]++;if(position!=0)reads[1]++;
                System.arraycopy(verified,(int)position,buffer,offset,count);return count;
            }
            @Override public long getSize(){return verified.length;}
            @Override public void close(){closed=true;}
        }){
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
                must(reads[0]>0&&reads[1]>0,"Android reader did not request random offsets");
            }finally{extractor.release();}
        }
    }
}
