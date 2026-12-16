package pro.veor.notes;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.os.Bundle;
import android.os.SystemClock;
import android.widget.Button;
import java.io.*;
import java.net.*;
import java.security.MessageDigest;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.json.*;

/** Test host only. No account, storage grant or network socket. */
public final class MainActivity extends Activity {
    static final String PKG="pro.veor.notes.otafix", NAME="Notes OTA Fixture";
    static final String ASSET=UpdatePolicy.ROOT+"v1.5.6/Notes.apk";
    static final String API="https://api.github.com/repos/georg1995105-hash/PhantomNotes/releases/latest";
    static final int PREFIX=327680, CHUNK=131072;
    static final AtomicInteger ASSETS=new AtomicInteger(), LOOKUPS=new AtomicInteger();
    static final CountDownLatch SAMPLE=new CountDownLatch(1), TIMEOUT=new CountDownLatch(1);
    static final CountDownLatch BLOCKED=new CountDownLatch(1), DISCONNECTED=new CountDownLatch(1);
    static volatile String digest;
    static volatile int total;
    static final int[] offsets={-1,-1,-1};
    static final int[] statuses={-1,-1,-1};
    private boolean foreground,started;
    volatile int installs,returns,lastResult;
    volatile String handoffFailure;
    NotesUpdate ota;
    Button manual;

    static int[] spacePalette(android.content.Context ignored){
        return new int[]{Color.WHITE,Color.LTGRAY,0xff4362a3,Color.BLACK};
    }
    @Override public void onCreate(Bundle state){
        super.onCreate(state);
        if(!PKG.equals(getPackageName())||checkSelfPermission("android.permission.INTERNET")==0||
                checkSelfPermission("android.permission.INSTALL_PACKAGES")==0)
            throw new AssertionError("Unexpected identity or privileges");
        if(digest==null)installSyntheticFactory();
        ota=new NotesUpdate(this,()->foreground);
        manual=new Button(this);
        manual.setAllCaps(false);
        manual.setText("Проверить обновления");
        manual.setOnClickListener(v->{started=true;ota.check(true);});
        setContentView(manual);
    }
    private void installSyntheticFactory(){
        try(InputStream in=getAssets().open("next.apk");ByteArrayOutputStream out=new ByteArrayOutputStream()){
            byte[] b=new byte[32768];int n;
            while((n=in.read(b))>=0)out.write(b,0,n);
            byte[] content=out.toByteArray();
            total=content.length;
            digest=UpdatePolicy.hex(MessageDigest.getInstance("SHA-256").digest(content));
            JSONObject asset=new JSONObject().put("name","Notes.apk").put("browser_download_url",ASSET)
                    .put("size",total).put("digest","sha256:"+digest);
            byte[] metadata=new JSONObject().put("tag_name","v1.5.6").put("assets",new JSONArray().put(asset))
                    .toString().getBytes(java.nio.charset.StandardCharsets.UTF_8);
            URL.setURLStreamHandlerFactory(protocol->!"https".equals(protocol)?null:new URLStreamHandler(){
                @Override protected URLConnection openConnection(URL url)throws IOException{
                    if(!UpdatePolicy.trustedHost(url))throw new IOException("Unexpected fixture host");
                    String path=url.toExternalForm();
                    if(ASSET.equals(path))return new Reply(url,ASSETS.incrementAndGet(),content);
                    if(!API.equals(path))throw new IOException("Unexpected fixture URL");
                    LOOKUPS.incrementAndGet();
                    return new Reply(url,0,metadata);
                }
            });
        }catch(Exception e){throw new AssertionError("Fixture initialization failed",e);}
    }
    @Override protected void onStart(){super.onStart();foreground=true;}
    @Override protected void onResume(){
        super.onResume();if(started)getWindow().getDecorView().post(()->ota.resume());
    }
    @Override protected void onStop(){foreground=false;super.onStop();}
    @Override protected void onDestroy(){if(ota!=null)ota.destroy();super.onDestroy();}
    @Override public void startActivityForResult(Intent intent,int code){
        if(code==NotesUpdate.INSTALL_PACKAGE){
            installs++;
            if(!("content://"+PKG+".update/Notes-"+digest+".apk").equals(intent.getDataString())
                    ||(intent.getFlags()&Intent.FLAG_GRANT_READ_URI_PERMISSION)==0
                    ||!intent.getBooleanExtra(Intent.EXTRA_RETURN_RESULT,false))
                handoffFailure="Not the exact verified content URI, grant or result flag";
        }else if(code==NotesUpdate.INSTALL_SOURCES)handoffFailure="Android did not allow requesting the installer";
        super.startActivityForResult(intent,code);
    }
    @Override protected void onActivityResult(int request,int result,Intent data){
        super.onActivityResult(request,result,data);
        if(request==NotesUpdate.INSTALL_SOURCES)ota.sourcesReturned();
        if(request==NotesUpdate.INSTALL_PACKAGE){
            lastResult=result;
            returns++;
            ota.installerReturned(result);
        }
    }

    private static final class Reply extends HttpURLConnection {
        private final byte[] body;
        private final int attempt;
        private int offset;
        Reply(URL url,int attempt,byte[] content){super(url);this.attempt=attempt;body=content;}
        @Override public void connect()throws IOException{
            if(connected)return;
            String range=getRequestProperty("Range");
            if(attempt>0){
                if(attempt>3)throw new IOException("Unexpected asset re-fetch");
                if(range!=null&&range.matches("bytes=[0-9]+-"))
                    offset=Integer.parseInt(range.substring(6,range.length()-1));
                else if(range!=null)throw new IOException("Malformed test range");
                if(offset<0||offset>=body.length)throw new IOException("Bad test range");
                offsets[attempt-1]=offset;
                statuses[attempt-1]=offset==0?200:206;
            }
            connected=true;
        }
        @Override public int getResponseCode()throws IOException{connect();return offset==0?200:206;}
        @Override public String getHeaderField(String key){
            if("Content-Length".equalsIgnoreCase(key))return Integer.toString(body.length-offset);
            if("Content-Range".equalsIgnoreCase(key)&&offset>0)
                return "bytes "+offset+"-"+(body.length-1)+"/"+body.length;
            return null;
        }
        @Override public String getContentEncoding(){return null;}
        private static void gate(CountDownLatch latch)throws IOException{
            try{if(!latch.await(35,TimeUnit.SECONDS))throw new IOException("Test did not reach expected UI");}
            catch(InterruptedException e){Thread.currentThread().interrupt();throw new InterruptedIOException();}
        }
        @Override public InputStream getInputStream()throws IOException{
            connect();
            if(attempt==0)return new ByteArrayInputStream(body);
            return new InputStream(){
                int at=offset;
                @Override public int read(byte[] b,int off,int len)throws IOException{
                    if(at==body.length)return -1;
                    if(attempt==1&&at>=PREFIX){gate(TIMEOUT);throw new SocketTimeoutException("Test timeout");}
                    if(attempt==1&&at==CHUNK)gate(SAMPLE);
                    if(attempt==2&&at>=offset+CHUNK){
                        BLOCKED.countDown();gate(DISCONNECTED);throw new SocketException("Test cancelled");
                    }
                    // Exercise production speed sampling (450 ms); barriers hold
                    // each sample long enough for a real UI observation.
                    if(attempt<3)SystemClock.sleep(610);
                    int n=Math.min(len,(attempt==1?PREFIX:body.length)-at);
                    System.arraycopy(body,at,b,off,n);at+=n;return n;
                }
                @Override public int read()throws IOException{byte[] b=new byte[1];return read(b,0,1)<0?-1:b[0]&255;}
            };
        }
        @Override public void disconnect(){if(attempt==2)DISCONNECTED.countDown();}
        @Override public boolean usingProxy(){return false;}
    }
}
