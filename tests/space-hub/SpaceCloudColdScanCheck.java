package pro.veor.notes;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.storage.StorageManager;
import android.os.storage.StorageVolume;
import java.io.*;
import java.nio.file.*;
import java.util.List;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;

/** Cold JobScheduler process, with saved local settings but no Activity or foreground service. */
final class SpaceCloudColdScanCheck {
    static final long WAIT=TimeUnit.SECONDS.toNanos(5);
    static final class App extends Context {
        final SharedPreferences prefs=new SharedPreferences();
        final CountDownLatch started=new CountDownLatch(1),release=new CountDownLatch(1);
        final AtomicInteger scans=new AtomicInteger();
        final File shared,internal;
        volatile boolean fault;
        App(Path dir)throws IOException{
            shared=Files.createDirectory(dir.resolve("auto-volume")).toFile();
            internal=Files.createDirectory(dir.resolve("app-private")).toFile();
            prefs.edit().putString("code",SpaceCode.fresh()).putBoolean("auto",true).apply();
            Files.write(shared.toPath().resolve("sample.pdf"),new byte[]{1,2,3});
            Files.write(internal.toPath().resolve("private.txt"),new byte[]{4});
        }
        public File getCacheDir(){return internal;}
        public File getNoBackupFilesDir(){return internal;}
        public SharedPreferences getSharedPreferences(String name,int flags){return prefs;}
        public <T> T getSystemService(Class<T> type){
            return type.cast(new StorageManager(new StorageVolume(shared)){
                public List<StorageVolume> getStorageVolumes(){
                    scans.incrementAndGet();started.countDown();
                    try{if(!release.await(10,TimeUnit.SECONDS))throw new AssertionError("scan stalled");}
                    catch(InterruptedException stopped){throw new AssertionError(stopped);}
                    if(fault)throw new IllegalStateException("test volume unavailable");
                    return super.getStorageVolumes();
                }
            });
        }
    }
    interface Probe {void run()throws IOException;}
    static void denied(Probe probe)throws IOException {
        try{probe.run();throw new AssertionError("Unexpected write census");}catch(IOException expected){}
    }
    static void run(Path dir)throws Exception{
        App app=new App(dir);
        SpaceHub hub=SpaceHub.get(app);
        // The former writer path repeated this lookup without requesting a scan.
        for(int i=0;i<4;i++)denied(hub::cloudCensus);
        denied(()->hub.writerCensus(()->false,WAIT));
        app.prefs.edit().putBoolean("auto",false).apply();
        denied(()->hub.writerCensus(()->true,WAIT));
        app.prefs.edit().putBoolean("auto",true).apply();
        assert hub.writerCensus(()->true,0)==null;
        assert app.scans.get()==0 : "scanned without permission or job time";

        AtomicBoolean live=new AtomicBoolean(true);
        FutureTask<SpaceHub.Census> cold=new FutureTask<>(()->hub.writerCensus(live::get,WAIT));
        new Thread(cold,"job").start();
        assert app.started.await(5,TimeUnit.SECONDS)&&!cold.isDone();
        assert hub.writerCensus(()->true,TimeUnit.MILLISECONDS.toNanos(10))==null : "pending scan is not a failed transfer";
        live.set(false);
        try{cold.get(2,TimeUnit.SECONDS);throw new AssertionError("paused writer acquired a census");}
        catch(ExecutionException e){assert e.getCause() instanceof InterruptedIOException;}

        app.release.countDown();
        SpaceHub.Census ready=hub.writerCensus(()->true,WAIT);
        assert ready!=null&&hub.cloudCensusCurrent(ready)&&ready.files.size()==1;
        assert ready.files.get(0).name.equals("sample.pdf")&&ready.files.get(0).size==3;
        assert app.scans.get()==1 : "duplicate storage walk";
        assert hub.writerCensus(()->true,WAIT).catalog==ready.catalog&&app.scans.get()==1;
        denied(()->hub.writerCensus(()->false,WAIT));

        app.fault=true;hub.scan();
        denied(()->hub.writerCensus(()->true,WAIT));
        assert !hub.cloudCensusCurrent(ready) : "failed scan left stale catalogue writable";
        app.fault=false;
        Files.write(app.shared.toPath().resolve("new.pdf"),new byte[]{5,6});
        assert hub.writerCensus(()->true,WAIT).files.size()==2 : "no recovery after storage returned";
        assert SpaceService.starts==0&&SpaceService.stops==0 : "touched the independent LAN service";
        assert hub.offlineFiles().isEmpty()&&!hub.autoWritable() : "changed local consent";
        System.out.println("PASS cold cloud writer: bounded scan without FGS, no consent or partial census, cancellation, reuse and recovery");
    }
    public static void main(String[] args){
        try{run(Paths.get(args[0]));System.exit(0);}
        catch(Throwable failure){failure.printStackTrace();System.exit(1);}
    }
}
