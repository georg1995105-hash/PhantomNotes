package pro.veor.notes;

import android.app.job.JobInfo;
import android.app.job.JobParameters;
import android.app.job.JobScheduler;
import android.app.job.JobService;
import android.content.ComponentName;
import android.content.Context;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.os.Handler;
import android.os.Looper;
import java.io.IOException;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;
import pro.veor.notes.cloudlab.CloudTransport;

/** Short, unique Android jobs; no foreground-service or idle network link. */
public final class SpaceCloudJobs extends JobService {
    static final int PERIODIC=0x4e434c31, FIRST=0x4e434c32, FOLLOWUP=0x4e434c33;
    static final long MINUTE=60_000L, BUDGET=90_000L;
    static final long HEALTHY_CONTINUATION_DELAY_MS=15_000L, FAILURE_RETRY_DELAY_MS=MINUTE;
    private static final Handler MAIN=new Handler(Looper.getMainLooper());
    private static final AtomicReference<Run> RUNNING=new AtomicReference<>();
    private static final ThreadPoolExecutor WORK=new ThreadPoolExecutor(0,1,12,TimeUnit.SECONDS,
        new ArrayBlockingQueue<>(1),r->new Thread(r,"NotesCloudBatch"));
    private static final ScheduledThreadPoolExecutor CLOCK=new ScheduledThreadPoolExecutor(1,
        r->new Thread(r,"NotesCloudDeadline"));
    static{
        CLOCK.setRemoveOnCancelPolicy(true);
        CLOCK.setKeepAliveTime(12,TimeUnit.SECONDS);
        CLOCK.allowCoreThreadTimeOut(true);
    }

    private static JobInfo job(Context c,long latency,SpaceCloudConfig.State profile,int id){
        JobInfo.Builder b=new JobInfo.Builder(id,new ComponentName(c,SpaceCloudJobs.class))
            .setPersisted(true).setRequiresBatteryNotLow(true).setRequiresStorageNotLow(true)
            .setRequiredNetworkType(profile.unmetered?JobInfo.NETWORK_TYPE_UNMETERED:JobInfo.NETWORK_TYPE_ANY)
            .setBackoffCriteria(FAILURE_RETRY_DELAY_MS,JobInfo.BACKOFF_POLICY_EXPONENTIAL);
        if(id==PERIODIC)b.setPeriodic(15*MINUTE,5*MINUTE);
        else if(latency>0)b.setMinimumLatency(latency);
        return b.build();
    }
    private static boolean schedule(Context c,JobScheduler scheduler,long latency,SpaceCloudConfig.State now,int id){
        if(!SpaceCloudConfig.canAutomaticallyBatch(c,now))return false;
        try{
            boolean ok=scheduler.schedule(job(c,latency,now,id))==JobScheduler.RESULT_SUCCESS;
            // Do not leave a stale job if the owner changed the scope in flight.
            if(ok&&!SpaceCloudConfig.canAutomaticallyBatch(c,now)){
                // A new generation can install its own schedule when it is committed.
                if(!SpaceCloudConfig.canAutomaticallyBatch(c,SpaceCloudConfig.state(c)))scheduler.cancel(id);
                return false;
            }
            return ok;
        }catch(RuntimeException unavailable){return false;}
    }
    static void ensure(Context c){
        SpaceCloudConfig.State now=SpaceCloudConfig.state(c);
        if(!SpaceCloudConfig.canAutomaticallyBatch(c,now)){
            if(now.hasProfile())cancelInactive(c);
            return;
        }
        JobScheduler scheduler=c.getSystemService(JobScheduler.class);
        if(scheduler==null)return;
        try{
            if(scheduler.getPendingJob(PERIODIC)==null&&schedule(c,scheduler,0,now,PERIODIC)){
                if(scheduler.getPendingJob(FIRST)==null&&scheduler.getPendingJob(FOLLOWUP)==null)
                    schedule(c,scheduler,0,now,FIRST);
            }
        }catch(RuntimeException ignored){}
    }
    private static void again(Context c,SpaceCloudConfig.State now,int finishedId,long minimumDelay){
        JobScheduler scheduler=c.getSystemService(JobScheduler.class);
        if(scheduler==null)return;
        // A JobService completion can still be pending in the system server.
        // Never replace or wait for the same running job. Alternate the two
        // one-shot IDs, coalescing any successor already waiting to run.
        int next=finishedId==FIRST?FOLLOWUP:FIRST;
        try{
            if(scheduler.getPendingJob(next)==null&&
                (finishedId==FIRST||finishedId==FOLLOWUP||scheduler.getPendingJob(FOLLOWUP)==null))
                schedule(c,scheduler,minimumDelay,now,next);
        }catch(RuntimeException ignored){}
    }
    static Network activeNetwork(Context c,boolean unmetered){
        try{
            ConnectivityManager m=c.getSystemService(ConnectivityManager.class);
            Network route=m==null?null:m.getActiveNetwork();
            return allowed(c,route,unmetered)?route:null;
        }catch(RuntimeException unavailable){return null;}
    }
    static boolean allowed(Context c,Network route,boolean unmetered){
        if(route==null)return false;
        try{
            ConnectivityManager m=c.getSystemService(ConnectivityManager.class);
            NetworkCapabilities n=m==null?null:m.getNetworkCapabilities(route);
            return n!=null&&n.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                &&n.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
                &&(!unmetered||n.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED));
        }catch(RuntimeException unavailable){return false;}
    }
    static void cancel(Context c){
        Run running=RUNNING.get();
        if(running!=null)running.stop();
        cancelSchedule(c);
    }
    static void automaticChanged(Context c){
        Run running=RUNNING.get();
        if(running!=null&&!running.admitted()){
            if(running.visible!=null)running.visible.close();else running.stop();
        }
        if(SpaceCloudConfig.state(c).automatic){ensure(c);return;}
        cancelSchedule(c);
    }
    private static void cancelInactive(Context c){
        if(!SpaceCloudConfig.canAutomaticallyBatch(c,SpaceCloudConfig.state(c)))cancelSchedule(c);
    }
    private static void cancelSchedule(Context c){
        JobScheduler scheduler=c.getSystemService(JobScheduler.class);
        if(scheduler!=null)try{scheduler.cancel(FIRST);scheduler.cancel(FOLLOWUP);scheduler.cancel(PERIODIC);}catch(RuntimeException ignored){}
    }
    /** UI button only. Opening a screen is automatic, not a manual request. */
    static boolean foreground(Context app,Runnable done){return foreground(app,done,true);}
    static boolean automaticForeground(Context app,Runnable done){return foreground(app,done,false);}
    private static boolean foreground(Context app,Runnable done,boolean refresh){
        SpaceCloudConfig.State now=SpaceCloudConfig.state(app);
        if(!SpaceCloudConfig.canAutomaticallyBatch(app,now))return false;
        Network route=activeNetwork(app,now.unmetered);
        if(route==null)return false;
        Run run=new Run(app.getApplicationContext(),now,route,done,null,null);
        if(refresh)run.cancel.requireFreshCatalog();
        return enqueue(run);
    }
    /** Screen-owned manual lease. No JobScheduler hand-off, and at most
     * twenty minutes of bounded in-process work per explicit user gesture. */
    static VisibleSync visibleSync(Context app,Runnable changed){
        VisibleSync session=new VisibleSync(app.getApplicationContext(),SpaceCloudConfig.state(app),changed);
        if(!session.startBatch())return null;
        MAIN.postDelayed(session.expire,VisibleSync.MAX_DURATION);
        return session;
    }
    static final class VisibleSync implements AutoCloseable {
        private static final long MAX_DURATION=20*MINUTE;
        private final long started=System.nanoTime();
        private final Context app;
        private final SpaceCloudConfig.State expected;
        private final Runnable changed;
        private final java.util.concurrent.atomic.AtomicBoolean closed=new java.util.concurrent.atomic.AtomicBoolean();
        private final Runnable next=()->{if(!startBatch())close();};
        private final Runnable expire=this::close;
        private boolean firstBatch=true;
        VisibleSync(Context app,SpaceCloudConfig.State expected,Runnable changed){
            this.app=app;this.expected=expected;this.changed=changed;
        }
        boolean active(){return !closed.get();}
        boolean available(){return active()&&System.nanoTime()-started<TimeUnit.MILLISECONDS.toNanos(MAX_DURATION)
            &&SpaceCloudConfig.canContinueVisible(app,expected);}
        private boolean startBatch(){
            if(!available())return false;
            Network route=activeNetwork(app,expected.unmetered);
            if(route==null)return false;
            Run run=new Run(app,expected,route,null,null,this);
            if(firstBatch)run.cancel.requireFreshCatalog();
            if(!enqueue(run))return false;
            firstBatch=false;return true;
        }
        void finished(boolean more){
            if(!available()||!more){close();return;}
            // Yield between slices. The screen closes this lease onStop;
            // both the pending callback and any active socket are cancelled.
            MAIN.postDelayed(next,500);
            changed.run();
        }
        @Override public void close(){
            if(!closed.compareAndSet(false,true))return;
            MAIN.removeCallbacks(next);MAIN.removeCallbacks(expire);
            Run run=RUNNING.get();
            if(run!=null&&run.visible==this)run.stop();
            MAIN.post(changed);
        }
    }
    static boolean running(SpaceCloudConfig.State expected){
        Run run=RUNNING.get();
        return run!=null&&run.expected.generation.equals(expected.generation);
    }
    private static boolean enqueue(Run run){
        if(!RUNNING.compareAndSet(null,run))return false;
        try{WORK.execute(run::work);return true;}
        catch(RejectedExecutionException full){RUNNING.compareAndSet(run,null);return false;}
    }

    private final java.util.Map<Integer,Run> started=new java.util.HashMap<>();
    @Override public boolean onStartJob(JobParameters params){
        SpaceCloudConfig.State state=SpaceCloudConfig.state(this);
        Network route=params.getNetwork();
        if(!SpaceCloudConfig.canAutomaticallyBatch(this,state)){
            MAIN.post(()->cancelInactive(getApplicationContext()));
            return false;
        }
        if(!allowed(this,route,state.unmetered))return false;
        Context c=getApplicationContext();
        Run run=new Run(c,state,route,null,()->{
            Run old=started.get(params.getJobId());
            if(old==null||old.job!=params)return;
            started.remove(params.getJobId());
            // Android's exponential failure backoff is for failures, not
            // forward progress through a deliberately bounded archive.
            jobFinished(params,old.retry&&SpaceCloudConfig.canAutomaticallyBatch(c,state));
            if(old.more)again(c,state,params.getJobId(),HEALTHY_CONTINUATION_DELAY_MS);
        },null);
        run.job=params;
        if(!enqueue(run))return false;
        started.put(params.getJobId(),run);
        return true;
    }
    @Override public boolean onStopJob(JobParameters params){
        // Android unparcels a fresh JobParameters on each Binder call. Only
        // our own posted on-finish path can compare the original by identity.
        Run run=started.remove(params.getJobId());
        if(run==null)return false;
        run.stop();
        return SpaceCloudConfig.canAutomaticallyBatch(this,run.expected);
    }
    @Override public void onNetworkChanged(JobParameters params){
        Run run=started.get(params.getJobId());
        if(run!=null&&!java.util.Objects.equals(run.cancel.network,params.getNetwork()))run.stop(Run.Stop.NETWORK);
    }
    @Override public void onDestroy(){
        for(Run run:started.values())run.stop();
        started.clear();super.onDestroy();
    }
    private static final class Run {
        final Context app;
        final SpaceCloudConfig.State expected;
        final Runnable finished,jobFinished;
        final SpaceCloudRuntime.Cancel cancel;
        final VisibleSync visible;
        // Android can interrupt a healthy transfer for quotas or a route
        // change. Preserve the existing failure count; a genuine request
        // deadline still consumes one retry. The first reason wins.
        enum Stop { PLATFORM, NETWORK, DEADLINE }
        final AtomicReference<Stop> stopReason=new AtomicReference<>();
        volatile Thread worker;
        JobParameters job;
        boolean retry,more;
        long lastProgress;
        Run(Context app,SpaceCloudConfig.State expected,Network route,Runnable finished,Runnable jobFinished,VisibleSync visible){
            this.app=app;this.expected=expected;this.finished=finished;this.jobFinished=jobFinished;this.visible=visible;
            cancel=new SpaceCloudRuntime.Cancel(()->admitted()
                &&allowed(app,route,expected.unmetered),item->{
                    long now=System.nanoTime();
                    if(now-lastProgress<TimeUnit.MILLISECONDS.toNanos(500)&&item.complete<item.total)return;
                    lastProgress=now;SpaceCloudConfig.progress(app,expected,item);
                },route);
        }
        // An explicit refresh does not grant detached work permission.
        // Only a live screen lease substitutes for the automatic policy.
        boolean admitted(){
            return visible!=null?visible.available():SpaceCloudConfig.canAutomaticallyBatch(app,expected);
        }
        void stop(){stop(Stop.PLATFORM);}
        void stop(Stop reason){
            stopReason.compareAndSet(null,reason);
            cancel.close();
            synchronized(this){if(worker!=null)worker.interrupt();}
        }
        private SpaceCloudRuntime.WaitReason failureReason(Exception failure){
            CloudTransport.TemporaryFailure remote=CloudTransport.temporaryFailure(failure);
            if(remote!=null)switch(remote){
                case SERVER:return SpaceCloudRuntime.WaitReason.SERVER;
                case THROTTLED:return SpaceCloudRuntime.WaitReason.THROTTLED;
                case TIMEOUT:return SpaceCloudRuntime.WaitReason.TIMEOUT;
            }
            return cancel.phase();
        }
        void work(){
            ScheduledFuture<?> deadline=null;
            ConnectivityManager m=app.getSystemService(ConnectivityManager.class);
            ConnectivityManager.NetworkCallback routeLoss=new ConnectivityManager.NetworkCallback(){
                @Override public void onLost(Network route){if(route.equals(cancel.network))stop(Stop.NETWORK);}
                @Override public void onCapabilitiesChanged(Network route,NetworkCapabilities caps){
                    if(route.equals(cancel.network)&&(!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                        ||!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
                        ||expected.unmetered&&!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)))stop(Stop.NETWORK);
                }
            };
            boolean watching=false;
            synchronized(this){worker=Thread.currentThread();}
            try(SpaceCloudRuntime.Profile profile=SpaceCloudConfig.open(app,expected,true)){
                if(!admitted())return;
                if(!allowed(app,cancel.network,expected.unmetered)){
                    retry=SpaceCloudConfig.interruptedBatch(app,expected,SpaceCloudRuntime.WaitReason.NETWORK);return;
                }
                // Lazy engine setup; does not launch the separate local LAN service.
                SpaceHub.get(app);
                SpaceCloudEngine.bootstrap();
                if(m!=null){
                    // This is a passive lease only during one running batch;
                    // it must not stay registered when the app is idle.
                    m.registerNetworkCallback(new NetworkRequest.Builder()
                        .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                        .removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN).build(),routeLoss);
                    watching=true;
                }
                cancel.throwIfCancelled();
                long budget=Math.min(BUDGET,profile.expiresAt-System.currentTimeMillis());
                if(budget<=0)throw new java.io.InterruptedIOException("Cloud key expired");
                deadline=CLOCK.schedule(()->stop(Stop.DEADLINE),budget,TimeUnit.MILLISECONDS);
                SpaceCloudConfig.mark(app,expected,SpaceCloudConfig.Status.SYNCING,null);
                boolean write=expected.writer&&expected.limit>0;
                SpaceCloudRuntime.Result result=SpaceCloudRuntime.backend().sync(app,profile,cancel,write,
                    TimeUnit.MILLISECONDS.toNanos(budget));
                cancel.throwIfCancelled();
                SpaceCloudConfig.Status status;
                switch(result.outcome){
                    case DONE:status=SpaceCloudConfig.Status.DONE;break;
                    case CONTINUE:status=SpaceCloudConfig.Status.SCHEDULED;more=true;break;
                    case WAIT:retry=SpaceCloudConfig.transientFailure(app,expected,cancel.phase());return;
                    case LOW_SPACE:status=SpaceCloudConfig.Status.LOW_SPACE;break;
                    case OVER_LIMIT:status=SpaceCloudConfig.Status.OVER_LIMIT;break;
                    default:SpaceCloudConfig.blocked(app,expected,SpaceCloudRuntime.Blocked.Reason.TRUST);return;
                }
                SpaceCloudConfig.mark(app,expected,status,result.plan);
            }catch(SpaceCloudRuntime.Blocked refused){
                SpaceCloudConfig.blocked(app,expected,refused.reason);
            }catch(IOException|RuntimeException failure){
                if(!admitted())return;
                Stop stopped=stopReason.get();
                if(stopped==Stop.PLATFORM||stopped==Stop.NETWORK){
                    retry=SpaceCloudConfig.interruptedBatch(app,expected,stopped==Stop.NETWORK?
                        SpaceCloudRuntime.WaitReason.NETWORK:SpaceCloudRuntime.WaitReason.SYSTEM);
                }else retry=SpaceCloudConfig.transientFailure(app,expected,stopped==Stop.DEADLINE?
                    SpaceCloudRuntime.WaitReason.DEADLINE:failureReason(failure));
            }finally{
                if(deadline!=null)deadline.cancel(false);
                if(watching)try{m.unregisterNetworkCallback(routeLoss);}catch(RuntimeException ignored){}
                synchronized(this){worker=null;}
                cancel.close();
                Thread.interrupted();
                RUNNING.compareAndSet(this,null);
                MAIN.post(()->{
                    if(finished!=null)finished.run();
                    // A foreground run has no JobParameters to request
                    // Android backoff. Preserve the bounded retry instead of
                    // silently falling back to the next periodic run.
                    if(visible!=null)visible.finished(more);
                    else if(jobFinished!=null)jobFinished.run();
                    else if(retry||more)again(app,expected,0,more?HEALTHY_CONTINUATION_DELAY_MS:FAILURE_RETRY_DELAY_MS);
                    cancelInactive(app);
                });
            }
        }
    }
}
