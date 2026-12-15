package pro.veor.notes;

import android.app.Activity;
import android.app.Instrumentation;
import android.app.job.JobInfo;
import android.app.job.JobScheduler;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.os.ParcelFileDescriptor;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.TextView;
import java.io.File;
import java.io.IOException;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;

/** Disposable isolated app ID, no INTERNET permission, no production data/signing. */
public final class SpaceCloudAndroidTest extends Instrumentation {
    private boolean lifecycle;
    private static void yes(boolean condition,String reason){if(!condition)throw new AssertionError(reason);}
    @Override public void onCreate(Bundle args){super.onCreate(args);lifecycle=args!=null&&"true".equals(args.getString("lifecycle"));start();}
    @Override public void onStart(){
        Bundle out=new Bundle();
        try{
            if(lifecycle){proofLifecycle();out.putString("stream","\nPASS Android JobService start, OS stop, transport cancellation, restart, pause\n");}
            else{proof();out.putString("stream","\nPASS Android Keystore, consent, JobScheduler, paused settings, safe disconnect\n");}
            finish(Activity.RESULT_OK,out);
        }
        catch(Throwable failure){out.putString("stream","\nFAIL cloud fixture: "+failure+"\n");finish(Activity.RESULT_CANCELED,out);}
    }
    private Context fixture(){
        Context app=getTargetContext();
        yes("pro.veor.notes.cloudfixture".equals(app.getPackageName()),"not a disposable fixture");
        yes(app.checkSelfPermission(android.Manifest.permission.INTERNET)!=0,"fixture must not have internet");
        yes((app.getApplicationInfo().flags&android.content.pm.ApplicationInfo.FLAG_ALLOW_BACKUP)==0,"backups on");
        return app;
    }
    private void phase(String message){
        Bundle status=new Bundle();status.putString("stream","\nCloud fixture: "+message+"\n");sendStatus(1,status);
    }
    private void proof()throws Exception{
        Context app=fixture();
        phase("Keystore and sealed profile");SpaceCloudConfig.forget(app);
        JobScheduler scheduler=app.getSystemService(JobScheduler.class);
        SpaceCloudJobs.cancel(app);SpaceCloudJobs.ensure(app);
        yes(scheduler.getPendingJob(SpaceCloudJobs.PERIODIC)==null,"default scheduled a job");
        byte[] secret="synthetic-only-fixture-secret".getBytes(StandardCharsets.US_ASCII),seed=new byte[32];
        Arrays.fill(seed,(byte)31);
        long expires=System.currentTimeMillis()+3600_000;
        try(SpaceCloudRuntime.Profile p=new SpaceCloudRuntime.Profile("fixture-bucket","fixture-key-id",secret,seed,true,true,0,"",expires)){
            SpaceCloudConfig.save(app,p);
            File file=new File(app.getNoBackupFilesDir(),"notes-cloud-grant-v1");
            String sealed=new String(Files.readAllBytes(file.toPath()),StandardCharsets.ISO_8859_1);
            yes(!sealed.contains(new String(secret,StandardCharsets.US_ASCII))&&!sealed.contains(p.accessKey),"credential is cleartext");
            SpaceCloudConfig.State s=SpaceCloudConfig.state(app);
            try(SpaceCloudRuntime.Profile opened=SpaceCloudConfig.open(app,s,false)){
                yes(p.vaultId.equals(opened.vaultId)&&Arrays.equals(secret,opened.secret)&&opened.expiresAt==expires,
                    "credential did not survive reopen");
            }
            yes(!SpaceCloudConfig.enable(app,s,4096,true,true,true),"enabled without connectivity/scope verification");
            SpaceCloudConfig.recordCheck(app,s,new SpaceCloudRuntime.Plan(1,7,9,0,true,false));
            yes(!SpaceCloudConfig.enable(app,SpaceCloudConfig.state(app),4096,true,true,true),"unknown inventory enabled writes");
            SpaceCloudConfig.recordCheck(app,s,new SpaceCloudRuntime.Plan(1,7,9,0,true,true));
            s=SpaceCloudConfig.state(app);
            yes(!SpaceCloudConfig.enable(app,s,4096,true,false,true),"unconfirmed tariff enabled writes");
            yes(!SpaceCloudConfig.enable(app,s,0,true,true,true),"unbounded writes enabled");
            yes(!SpaceCloudConfig.enable(app,s,4096,true,true,false),"unresolved disclosed key enabled writes");
            yes(SpaceCloudConfig.enable(app,s,4096,true,true,true),"valid scope not activated");
            phase("Android scheduling constraints, retry limit and pause");
            SpaceCloudConfig.State live=SpaceCloudConfig.state(app);
            yes(live.enabled&&!SpaceCloudConfig.same(app,s),"epoch unchanged");
            SpaceCloudJobs.ensure(app);
            JobInfo job=scheduler.getPendingJob(SpaceCloudJobs.PERIODIC);
            yes(job!=null&&job.isPersisted()&&job.isPeriodic()&&job.isRequireBatteryNotLow()&&job.isRequireStorageNotLow(),
                "unexpected scheduler constraints");
            yes(job.getNetworkType()==JobInfo.NETWORK_TYPE_UNMETERED,"not Wi-Fi-only");
            SpaceCloudConfig.progress(app,live,new SpaceCloudRuntime.Progress(2,7,8192));
            yes(SpaceCloudConfig.state(app).completed==2&&SpaceCloudConfig.state(app).transferred==8192,
                "checkpoint progress lost");
            for(int i=1;i<=SpaceCloudConfig.MAX_RETRIES;i++)
                yes(SpaceCloudConfig.transientFailure(app,live)==(i<SpaceCloudConfig.MAX_RETRIES),"bad retry bound");
            yes(!SpaceCloudConfig.canBatch(app,live)&&SpaceCloudConfig.active(app,live),"hold blocks manual reads");
            yes(SpaceCloudConfig.retry(app,live)&&SpaceCloudConfig.canBatch(app,live),"explicit retry didn't reset hold");
            SpaceCloudConfig.pause(app);SpaceCloudJobs.cancel(app);
            yes(!SpaceCloudConfig.active(app,live)&&scheduler.getPendingJob(SpaceCloudJobs.PERIODIC)==null,"pause still active");
            try(SpaceCloudRuntime.Profile denied=SpaceCloudConfig.open(app,live,true)){throw new AssertionError("old work admitted");}
            catch(IOException expected){}
            phase("Paused settings and secure window");
            FutureTask<Void> window=new FutureTask<>(()->{
                Activity a=startActivitySync(new Intent(app,SpaceCloudSettings.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                runOnMainSync(()->{
                    yes((a.getWindow().getAttributes().flags&WindowManager.LayoutParams.FLAG_SECURE)!=0,"settings can be captured");
                    yes(label(a.getWindow().getDecorView(),"На паузе")&&label(a.getWindow().getDecorView(),"Включить автозагрузку"),"paused UI state missing");
                    a.finish();
                });
                return null;
            });
            Thread screen=new Thread(window,"FixturePausedSettings");screen.setDaemon(true);screen.start();
            window.get(60,TimeUnit.SECONDS);
            SpaceCloudConfig.State paused=SpaceCloudConfig.state(app);
            yes(SpaceCloudConfig.enable(app,paused,4096,true,true,true),"can't resume a valid profile");
            SpaceCloudConfig.State liveAgain=SpaceCloudConfig.state(app);
            SpaceCloudConfig.blocked(app,liveAgain,SpaceCloudRuntime.Blocked.Reason.ACCESS);
            yes(!SpaceCloudConfig.active(app,liveAgain)
                &&SpaceCloudConfig.state(app).status==SpaceCloudConfig.Status.UNAUTHORIZED,"a revoked key would retry");
            phase("Revoked access and local-only disconnect");SpaceCloudConfig.forget(app);
            yes(!file.exists()&&!SpaceCloudConfig.state(app).hasProfile(),"disconnect retained credentials");
            yes(!SpaceCloudConfig.recordCheck(app,live,new SpaceCloudRuntime.Plan(1,7,9,1,true,true)),"late check restored profile");
        }
        phase("Actual wall-clock expiry refuses opening and scheduling");
        try(SpaceCloudRuntime.Profile shortGrant=new SpaceCloudRuntime.Profile("fixture-bucket","fixture-expiry-key",
                secret,seed,false,false,0,"",System.currentTimeMillis()+8_000)){
            SpaceCloudConfig.save(app,shortGrant);
            SpaceCloudConfig.State pending=SpaceCloudConfig.state(app);
            until(pending::expired,"test key did not expire");
            try(SpaceCloudRuntime.Profile denied=SpaceCloudConfig.open(app,pending,false)){
                throw new AssertionError("expired key decrypted for settings check");
            }catch(IOException expected){}
            yes(!SpaceCloudConfig.enable(app,pending,0,false,false,false),"expired key enabled");
            SpaceCloudJobs.ensure(app);
            yes(scheduler.getPendingJob(SpaceCloudJobs.PERIODIC)==null,"expired grant scheduled a job");
        }finally{SpaceCloudConfig.forget(app);}
    }
    private void proofLifecycle()throws Exception{
        Context app=fixture();
        // Never synthesize Android network capability checks in product code.
        // This optional mode requires an emulator with a validated network, but
        // still runs in a package that lacks INTERNET and uses a fake backend.
        phase("Waiting for validated Android emulator route (no network requests from fixture)");
        until(()->SpaceCloudJobs.activeNetwork(app,false)!=null,"fixture needs a validated Android network (no provider call)");
        SpaceCloudJobs.cancel(app);SpaceCloudConfig.forget(app);
        AtomicInteger batches=new AtomicInteger();
        CountDownLatch first=new CountDownLatch(1),cancelled=new CountDownLatch(1);
        SpaceCloudRuntime.install(new SpaceCloudRuntime.Backend(){
            @Override public SpaceCloudRuntime.Plan inspect(Context ignored,SpaceCloudRuntime.Profile p,SpaceCloudRuntime.Cancel c){
                throw new AssertionError("worker must not invoke settings inspection");
            }
            @Override public SpaceCloudRuntime.Result sync(Context ignored,SpaceCloudRuntime.Profile p,SpaceCloudRuntime.Cancel c,
                                                             boolean mayUpload,long nanos)throws IOException{
                if(c.network==null||mayUpload||nanos<=0||!"fixture-read-key".equals(p.accessKey))
                    throw new IOException("invalid route, mode, budget or credentials");
                if(batches.incrementAndGet()==1){
                    Runnable forget=c.watch(cancelled::countDown);
                    try{
                        first.countDown();
                        while(!c.isCancelled())try{Thread.sleep(100);}catch(InterruptedException stopped){Thread.currentThread().interrupt();}
                        c.throwIfCancelled();
                    }finally{forget.run();}
                }
                c.report(new SpaceCloudRuntime.Progress(2,2,8368));
                return new SpaceCloudRuntime.Result(SpaceCloudRuntime.Outcome.DONE,new SpaceCloudRuntime.Plan(0,0,9,2,false,true));
            }
        });
        try(SpaceCloudRuntime.Profile p=new SpaceCloudRuntime.Profile("fixture-bucket","fixture-read-key",
                "read-only-android-fixture-secret".getBytes(StandardCharsets.US_ASCII),new byte[32],false,false,0,"",
                System.currentTimeMillis()+3600_000)){
            SpaceCloudConfig.save(app,p);
            SpaceCloudConfig.State pending=SpaceCloudConfig.state(app);
            SpaceCloudConfig.recordCheck(app,pending,new SpaceCloudRuntime.Plan(0,0,9,0,false,true));
            yes(SpaceCloudConfig.enable(app,pending,0,false,false,false),"read-only activation denied");
            SpaceCloudConfig.State live=SpaceCloudConfig.state(app);
            SpaceCloudJobs.ensure(app);
            String job=app.getPackageName()+" "+SpaceCloudJobs.FIRST;
            if(!first.await(3,TimeUnit.SECONDS))shell("cmd jobscheduler run -f -u current "+job);
            yes(first.await(35,TimeUnit.SECONDS),"OS never dispatched the first cloud batch");
            yes(SpaceCloudJobs.running(live)&&cancelled.getCount()==1,"fixture lost the job before the forced OS stop");
            yes(shell("cmd jobscheduler timeout -u current "+job).contains("Timing out:"),"OS found no running fixture job to stop");
            yes(cancelled.await(30,TimeUnit.SECONDS),"OS onStopJob did not close the active transport");
            until(()->!SpaceCloudJobs.running(live),"cancelled batch did not release its worker");
            shell("cmd jobscheduler run -f -u current "+job);
            until(()->SpaceCloudConfig.state(app).status==SpaceCloudConfig.Status.DONE,"OS did not finish the retried batch");
            yes(batches.get()==2&&SpaceCloudConfig.state(app).transferred==8368,"unexpected worker count or result");
            SpaceCloudConfig.pause(app);SpaceCloudJobs.cancel(app);
            yes(app.getSystemService(JobScheduler.class).getPendingJob(SpaceCloudJobs.PERIODIC)==null,"pause retained periodic job");
        }finally{SpaceCloudJobs.cancel(app);SpaceCloudConfig.forget(app);}
    }
    private static void until(BooleanSupplier done,String reason)throws Exception{
        long end=System.nanoTime()+TimeUnit.SECONDS.toNanos(35);
        while(!done.getAsBoolean()&&System.nanoTime()<end)Thread.sleep(100);
        yes(done.getAsBoolean(),reason);
    }
    private String shell(String command)throws IOException{
        try(InputStream pipe=new ParcelFileDescriptor.AutoCloseInputStream(getUiAutomation().executeShellCommand(command));
                ByteArrayOutputStream out=new ByteArrayOutputStream()){
            byte[] buf=new byte[300];int n;
            while((n=pipe.read(buf))!=-1){if(out.size()+n>4096)throw new IOException("unexpected JobScheduler shell output");out.write(buf,0,n);}
            // Report only a bounded framework diagnostic; shell never sees credentials.
            String result=out.toString("UTF-8").trim();phase("Android JobScheduler: "+result);return result;
        }
    }
    private static boolean label(View v,String expected){
        if(v instanceof TextView&&expected.contentEquals(((TextView)v).getText()))return true;
        if(v instanceof ViewGroup){
            ViewGroup group=(ViewGroup)v;
            for(int i=0;i<group.getChildCount();i++)if(label(group.getChildAt(i),expected))return true;
        }
        return false;
    }
}
