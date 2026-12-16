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
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import pro.veor.notes.cloudlab.CloudTransport;
import pro.veor.notes.cloudlab.CloudDiagnostic;

/** Short, unique Android jobs; no foreground-service or idle network link. */
public final class SpaceCloudJobs extends JobService {
    static final int PERIODIC=0x4e434c31, FIRST=0x4e434c32, FOLLOWUP=0x4e434c33;
    static final long MINUTE=60_000L, BUDGET=90_000L;
    static final long WRITER_BUDGET=120_000L;
    static final long PROGRESSING_WRITER_BUDGET=210_000L;
    static final long HEALTHY_CONTINUATION_DELAY_MS=15_000L, FAILURE_RETRY_DELAY_MS=MINUTE;
    private static final Handler MAIN=new Handler(Looper.getMainLooper());
    private static final AtomicReference<Run> RUNNING=new AtomicReference<>();
    private static final AtomicReference<VisibleSync> VISIBLE=new AtomicReference<>();
    private static final AtomicReference<WaitDiagnostic> WAIT_NOTE=new AtomicReference<>();
    private static final AtomicLong DIAGNOSTIC_RUN=new AtomicLong();
    private static final class WaitDiagnostic {
        final CloudDiagnosticScope<Network> scope;
        final SpaceCloudRuntime.WaitReason reason;
        final CloudDiagnostic.Sample detail;
        final long verifiedCopyBytes;
        final CloudTransport.TimeoutKind timeout;
        WaitDiagnostic(CloudDiagnosticScope<Network> scope,SpaceCloudRuntime.WaitReason reason,
                CloudDiagnostic.Sample detail,CloudTransport.TimeoutKind timeout,long verifiedCopyBytes){
            this.scope=scope;this.reason=reason;this.detail=detail;this.timeout=timeout;this.verifiedCopyBytes=verifiedCopyBytes;
        }
    }
    static CloudDiagnosticScope<Network> diagnosticScope(SpaceCloudConfig.State expected,Network route){
        return new CloudDiagnosticScope<>(expected.generation,expected.networkEpoch,expected.automaticEpoch,
            route,DIAGNOSTIC_RUN.get());
    }
    private static final CopyOnWriteArraySet<Runnable> leaseListeners=new CopyOnWriteArraySet<>();
    static synchronized void listenLease(Runnable listener){leaseListeners.add(listener);}
    static synchronized void unlistenLease(Runnable listener){
        leaseListeners.remove(listener);
        if(leaseListeners.isEmpty())WAIT_NOTE.set(null);
    }
    private static synchronized void recordWaitDiagnostic(WaitDiagnostic note){
        if(!leaseListeners.isEmpty())WAIT_NOTE.set(note);
    }
    private static void notifyLeaseReleased(){
        for(Runnable listener:leaseListeners)listener.run();
    }

    private static final long BULK_RECOVERY_NANOS=TimeUnit.MINUTES.toNanos(5);
    // Process-local: a fresh process starts with four requests again. A small
    // window never borrows health from another selected Android route/profile.
    private static final long SMALL_RECOVERY_NANOS=TimeUnit.MINUTES.toNanos(5);
    private static final class SmallRoute {
        final Network route; final String generation; final long at=System.nanoTime();
        SmallRoute(Network route,String generation){this.route=route;this.generation=generation;}
    }
    private static final java.util.ArrayDeque<SmallRoute> SMALL_COOLDOWNS=new java.util.ArrayDeque<>();
    private static void expireSmallCooldowns(){
        long now=System.nanoTime();
        while(!SMALL_COOLDOWNS.isEmpty()&&now-SMALL_COOLDOWNS.peekFirst().at>=SMALL_RECOVERY_NANOS)
            SMALL_COOLDOWNS.removeFirst();
    }
    private static synchronized boolean fasterSmall(Network route,String generation){
        expireSmallCooldowns();
        for(SmallRoute state:SMALL_COOLDOWNS)if(state.route.equals(route)&&state.generation.equals(generation))return false;
        return route!=null;
    }
    private static synchronized void coolSmall(Network route,String generation){
        if(route==null)return;
        expireSmallCooldowns();
        SMALL_COOLDOWNS.removeIf(state->state.route.equals(route)&&state.generation.equals(generation));
        if(SMALL_COOLDOWNS.size()>=4)SMALL_COOLDOWNS.removeFirst();
        SMALL_COOLDOWNS.addLast(new SmallRoute(route,generation));
    }
    // Keep recovery on one live route and profile. A new pair of long
    // calls must be earned by exact readback, not a timeout or a PUT ACK.
    private static ProgressingBulk progressingBulk,bufferedWrite;
    private static synchronized void rememberBufferedWrite(Network n,String g){
        if(n!=null&&(bufferedWrite==null||!bufferedWrite.valid(n,g)))
            bufferedWrite=new ProgressingBulk(n,g);
    }
    private static synchronized boolean bufferedWriteAvailable(Network n,String g){
        return bufferedWrite!=null&&bufferedWrite.valid(n,g)&&!bufferedWrite.probed;
    }
    private static synchronized boolean takeBufferedWrite(Network n,String g){
        if(!bufferedWriteAvailable(n,g))return false;
        bufferedWrite.probed=true;
        return true;
    }
    private static final class ProgressingBulk {
        final Network route;
        final String generation;
        final CloudTransport.BulkWindow window=new CloudTransport.BulkWindow(BULK_RECOVERY_NANOS);
        boolean probed;
        ProgressingBulk(Network route,String generation){this.route=route;this.generation=generation;}
        boolean valid(Network n,String g){
            return route.equals(n)&&generation.equals(g)&&window.current();
        }
    }
    private static synchronized void rememberProgressingBulk(Network n,String g){
        if(n!=null&&(progressingBulk==null||!progressingBulk.valid(n,g)))
            progressingBulk=new ProgressingBulk(n,g);
    }
    private static synchronized CloudTransport.BulkRecovery progressingBulkFor(Network n,String g){
        return progressingBulk!=null&&progressingBulk.valid(n,g)&&progressingBulk.window.available()
            ?progressingBulk.window:null;
    }
    private static final AtomicReference<SlowBulk> SLOW_BULK=new AtomicReference<>();
    private static final class SlowBulk {
        final Network route;
        final long at=System.nanoTime();
        SlowBulk(Network route){this.route=route;}
    }
    private static boolean useSingleBulk(Network route){
        SlowBulk slow=SLOW_BULK.get();
        if(slow==null)return false;
        if(!slow.route.equals(route)||System.nanoTime()-slow.at>=BULK_RECOVERY_NANOS){
            SLOW_BULK.compareAndSet(slow,null);
            return false;
        }
        return true;
    }
    private static final ThreadPoolExecutor WORK=new ThreadPoolExecutor(0,1,12,TimeUnit.SECONDS,
        new ArrayBlockingQueue<>(1),r->new Thread(r,"NotesCloudBatch"));
    private static final ScheduledThreadPoolExecutor CLOCK=new ScheduledThreadPoolExecutor(1,
        r->new Thread(r,"NotesCloudDeadline"));
    static{
        CLOCK.setRemoveOnCancelPolicy(true);
        CLOCK.setKeepAliveTime(12,TimeUnit.SECONDS);
        CLOCK.allowCoreThreadTimeOut(true);
    }

    private static NetworkRequest networkRequest(boolean unmetered){
        NetworkRequest.Builder request=new NetworkRequest.Builder()
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN);
        if(unmetered)request.addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED);
        return request.build();
    }
    private static JobInfo job(Context c,long latency,SpaceCloudConfig.State profile,int id){
        JobInfo.Builder b=new JobInfo.Builder(id,new ComponentName(c,SpaceCloudJobs.class))
            .setPersisted(true).setRequiresBatteryNotLow(true).setRequiresStorageNotLow(true)
            .setRequiredNetwork(networkRequest(profile.unmetered))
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
    private static long savedBackoff(SpaceCloudConfig.State expected){
        return expected.status==SpaceCloudConfig.Status.WAIT&&expected.failures>0?
            FAILURE_RETRY_DELAY_MS<<Math.min(3,expected.failures-1):0L;
    }
    private static void repairLegacyJob(Context c,JobScheduler scheduler,SpaceCloudConfig.State expected,int id){
        JobInfo old=scheduler.getPendingJob(id);
        if(old==null||!new ComponentName(c,SpaceCloudJobs.class).equals(old.getService()))return;
        Run current=RUNNING.get();
        if(current!=null&&current.job!=null&&current.job.getJobId()==id)return; // never interrupt active work
        NetworkRequest request=old.getRequiredNetwork();
        if(request==null)return; // released cloud jobs always declared a network
        if(request.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            &&!request.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
            &&!request.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
            &&request.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)==expected.unmetered)return;
        // Pending jobs survive APK updates. Replace only this app's old route
        // request, preserving its role and at least the existing retry delay.
        long delay=id==PERIODIC?0:Math.max(old.getMinLatencyMillis(),savedBackoff(expected));
        schedule(c,scheduler,delay,expected,id);
    }
    static synchronized void ensure(Context c){ensure(c,false);}
    private static synchronized void ensure(Context c,boolean policyChanged){
        SpaceCloudConfig.State now=SpaceCloudConfig.state(c);
        if(!SpaceCloudConfig.canAutomaticallyBatch(c,now)){
            if(now.hasProfile())cancelInactive(c);
            return;
        }
        JobScheduler scheduler=c.getSystemService(JobScheduler.class);
        if(scheduler==null)return;
        try{
            boolean fresh=scheduler.getPendingJob(PERIODIC)==null&&schedule(c,scheduler,0,now,PERIODIC);
            repairLegacyJob(c,scheduler,now,PERIODIC);
            repairLegacyJob(c,scheduler,now,FIRST);
            repairLegacyJob(c,scheduler,now,FOLLOWUP);
            // After process death or a simultaneous foreground run, the
            // periodic job can outlive a lost one-shot continuation. Repair
            // only a healthy queue, never a genuine WAIT/backoff or hold.
            if(VISIBLE.get()==null&&RUNNING.get()==null&&(fresh||policyChanged||now.status==SpaceCloudConfig.Status.SCHEDULED
                    ||now.status==SpaceCloudConfig.Status.SYNCING)&&scheduler.getPendingJob(FIRST)==null
                    &&scheduler.getPendingJob(FOLLOWUP)==null)
                schedule(c,scheduler,savedBackoff(now),now,FIRST);
        }catch(RuntimeException ignored){}
    }
    private static synchronized void again(Context c,SpaceCloudConfig.State now,int finishedId,long minimumDelay){
        if(VISIBLE.get()!=null)return; // Owned by the explicit screen lease.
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
    private static boolean routeAllowed(NetworkCapabilities n,boolean unmetered){
        return n!=null&&CloudNetworkPolicy.cloudRouteAllowed(n.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET),
            n.hasCapability(NetworkCapabilities.NET_CAPABILITY_CAPTIVE_PORTAL),unmetered,
            n.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED));
    }
    static Network activeNetwork(Context c,boolean unmetered){
        try{
            ConnectivityManager m=c.getSystemService(ConnectivityManager.class);
            Network route=m==null?null:m.getActiveNetwork();
            return route!=null&&routeAllowed(m.getNetworkCapabilities(route),unmetered)?route:null;
        }catch(RuntimeException unavailable){return null;}
    }
    // Identity only for the settings note when the default route is not admitted.
    static Network diagnosticDefaultRoute(Context c){
        try{
            ConnectivityManager m=c.getSystemService(ConnectivityManager.class);
            return m==null?null:m.getActiveNetwork();
        }catch(RuntimeException unavailable){return null;}
    }
    private static Network jobRoute(Context c,Network assigned,boolean unmetered){
        try{
            ConnectivityManager m=c.getSystemService(ConnectivityManager.class);
            Network active=m==null?null:m.getActiveNetwork();
            if(active==null)return null;
            NetworkCapabilities n=m.getNetworkCapabilities(active);
            if(!routeAllowed(n,unmetered))return null;
            return CloudNetworkPolicy.selectJobRoute(assigned,active,n.hasTransport(NetworkCapabilities.TRANSPORT_VPN));
        }catch(RuntimeException unavailable){return null;}
    }
    static boolean allowed(Context c,Network route,boolean unmetered){
        return route!=null&&route.equals(activeNetwork(c,unmetered));
    }
    static void networkPolicyChanged(Context c){
        VisibleSync visible=VISIBLE.get();
        if(visible!=null&&!visible.available())visible.close(false);
        Run run=RUNNING.get();
        if(run!=null&&!run.admitted())run.stop(Run.Stop.NETWORK);
        cancelSchedule(c);
        ensure(c,true);
    }
    static void cancel(Context c){
        VisibleSync visible=VISIBLE.get();
        if(visible!=null)visible.close(false);
        Run running=RUNNING.get();
        if(running!=null)running.stop();
        cancelSchedule(c);
    }
    static void automaticChanged(Context c){
        VisibleSync visible=VISIBLE.get();
        if(visible!=null&&!visible.available())visible.close(false);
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
    // A user opening the shared view should not inherit the background
    // cache for up to ten minutes; the existing auto opt-in and lease still apply.
    static boolean automaticForeground(Context app,Runnable done){return foreground(app,done,true);}
    private static boolean foreground(Context app,Runnable done,boolean refresh){
        SpaceCloudConfig.State now=SpaceCloudConfig.state(app);
        if(!SpaceCloudConfig.canAutomaticallyBatch(app,now))return false;
        Network route=activeNetwork(app,now.unmetered);
        if(route==null)return false;
        Run run=new Run(app.getApplicationContext(),now,route,done,null,null);
        if(refresh)run.cancel.requireFreshCatalog();
        return enqueue(run);
    }
    /** Screen-owned manual lease under either automatic setting. Automatic
     * work may resume separately after this lease closes. */
    static synchronized VisibleSync visibleSync(Context app,Runnable changed){
        VisibleSync session=new VisibleSync(app.getApplicationContext(),SpaceCloudConfig.state(app),changed);
        if(RUNNING.get()!=null||!VISIBLE.compareAndSet(null,session))return null;
        if(!session.startBatch()){session.close(false);return null;}
        MAIN.postDelayed(session.expire,VisibleSync.MAX_DURATION);
        return session;
    }
    static final class VisibleSync implements AutoCloseable {
        private static final long MAX_DURATION=20*MINUTE;
        private final long started=System.nanoTime();
        private final Context app;
        private final SpaceCloudConfig.State expected;
        private final Runnable changed;
        // null while active, otherwise whether closing should restore an
        // existing automatic schedule (never creates an auto opt-in).
        private final AtomicReference<Boolean> ended=new AtomicReference<>();
        private final Runnable next=()->{if(!startBatch())close();};
        private final Runnable expire=this::close;
        private boolean firstBatch=true;
        VisibleSync(Context app,SpaceCloudConfig.State expected,Runnable changed){
            this.app=app;this.expected=expected;this.changed=changed;
        }
        boolean active(){return ended.get()==null;}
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
        void finished(boolean more,boolean retry){
            if(!active()){
                if(Boolean.TRUE.equals(ended.get())&&SpaceCloudConfig.canAutomaticallyBatch(app,expected))
                    ensure(app); // the old worker has now drained
                return;
            }
            if(!available()||!more){
                close(false);
                // Only an already enabled auto policy may continue a manually
                // interrupted transfer or run its normal timeout/backoff.
                if(retry||more)again(app,expected,0,more?HEALTHY_CONTINUATION_DELAY_MS:FAILURE_RETRY_DELAY_MS);
                return;
            }
            // Yield between slices. The screen closes this lease onStop;
            // both the pending callback and any active socket are cancelled.
            MAIN.postDelayed(next,500);
            changed.run();
        }
        @Override public void close(){close(true);}
        void close(boolean resume){
            boolean resumeAutomatic=resume&&SpaceCloudConfig.canAutomaticallyBatch(app,expected);
            if(!ended.compareAndSet(null,resumeAutomatic))return;
            MAIN.removeCallbacks(next);MAIN.removeCallbacks(expire);
            VISIBLE.compareAndSet(this,null);
            Run run=RUNNING.get();
            if(run!=null&&run.visible==this)run.stop();
            else if(resumeAutomatic)ensure(app);
            MAIN.post(changed);
        }
    }
    static boolean running(SpaceCloudConfig.State expected){
        Run run=RUNNING.get();
        return run!=null&&SpaceCloudConfig.sameNetwork(run.expected,expected);
    }
    static String activeNote(SpaceCloudConfig.State expected,Network route){
        Run run=RUNNING.get();
        return run!=null&&!run.cancel.stopped()&&SpaceCloudConfig.sameNetwork(run.expected,expected)&&
            run.expected.automaticEpoch.equals(expected.automaticEpoch)&&run.cancel.network.equals(route)?
            activeNote(run.cancel):"";
    }
    static String activeNote(SpaceCloudRuntime.Cancel work){
        if(work.stopped())return "";
        CloudDiagnostic.Sample current=work.diagnostic.active();
        String phase;
        if(current!=null)phase=SpaceCloudNote.describe(current,null,true);
        else switch(work.phase()){
            case CATALOG:phase="Подготовка списка · запроса нет";break;
            case ORIGINALS:phase="Проверка файлов на устройстве · запроса нет";break;
            case COPY:phase="Подготовка или проверка копии на устройстве · запроса нет";break;
            default:phase="Подготовка синхронизации · запроса нет";
        }
        return SpaceCloudNote.confirmed(phase,work.diagnostic.verifiedCopyBytes());
    }
    static String waitNote(SpaceCloudConfig.State expected,CloudDiagnosticScope<Network> current){
        WaitDiagnostic note=WAIT_NOTE.get();
        if(note==null||expected.status!=SpaceCloudConfig.Status.WAIT)return "";
        if(!note.scope.matches(current)){
            WAIT_NOTE.compareAndSet(note,null);
            return "";
        }
        return note.reason==expected.waitReason?SpaceCloudNote.confirmed(
            note.detail==null?"":SpaceCloudNote.describe(note.detail,note.timeout,false),note.verifiedCopyBytes):"";
    }
    static void invalidateDiagnosticRoute(Network lost){
        WaitDiagnostic note=WAIT_NOTE.get();
        if(note!=null&&note.scope.loses(lost))WAIT_NOTE.compareAndSet(note,null);
    }
    private static synchronized boolean enqueue(Run run){
        if(VISIBLE.get()!=run.visible||!RUNNING.compareAndSet(null,run))return false;
        WAIT_NOTE.set(null);
        DIAGNOSTIC_RUN.incrementAndGet();
        try{WORK.execute(run::work);return true;}
        catch(RejectedExecutionException full){RUNNING.compareAndSet(run,null);return false;}
    }

    private final java.util.Map<Integer,Run> started=new java.util.HashMap<>();
    @Override public boolean onStartJob(JobParameters params){
        SpaceCloudConfig.State state=SpaceCloudConfig.state(this);
        if(!SpaceCloudConfig.canAutomaticallyBatch(this,state)){
            MAIN.post(()->cancelInactive(getApplicationContext()));
            return false;
        }
        Network route=jobRoute(this,params.getNetwork(),state.unmetered);
        if(route==null)return false;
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
        run.cancel.enableBulkLookahead(); // only a scheduled owner-authorized automatic job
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
        if(run!=null&&!java.util.Objects.equals(run.cancel.network,jobRoute(this,params.getNetwork(),run.expected.unmetered)))
            run.stop(Run.Stop.NETWORK);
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
            cancel=new SpaceCloudRuntime.Cancel(this::admitted,item->{
                    long now=System.nanoTime();
                    if(now-lastProgress<TimeUnit.MILLISECONDS.toNanos(500)&&item.complete<item.total)return;
                    lastProgress=now;SpaceCloudConfig.progress(app,expected,item);
                },route,expected.unmetered,()->allowed(app,route,expected.unmetered));
            if(useSingleBulk(route))cancel.singleBulkTransfer();
            if(fasterSmall(route,expected.generation))cancel.enableTinyBursts();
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
                case TIMEOUT:
                    CloudTransport.TimeoutInfo deadline=CloudTransport.timeoutInfo(failure);
                    // An HTTP 408 and a local transport deadline are different.
                    // Keep the reason closed and local: do not store a URL, key
                    // or exception text in settings, logs or network telemetry.
                    if(deadline==null)return SpaceCloudRuntime.WaitReason.TIMEOUT_HTTP;
                    switch(deadline.phase){
                        case DNS:case CONNECT:case TLS:return SpaceCloudRuntime.WaitReason.TIMEOUT_OPEN;
                    }
                    switch(deadline.request){
                        case UPLOAD:return SpaceCloudRuntime.WaitReason.TIMEOUT_UPLOAD;
                        case VERIFY_PACK:return SpaceCloudRuntime.WaitReason.TIMEOUT_VERIFY;
                        case LIST:return SpaceCloudRuntime.WaitReason.TIMEOUT_CATALOG;
                        case CDN_READ:return deadline.bulk?SpaceCloudRuntime.WaitReason.TIMEOUT_VERIFY:
                            SpaceCloudRuntime.WaitReason.TIMEOUT_READ;
                        case GET_OBJECT:case GET_RANGE:return SpaceCloudRuntime.WaitReason.TIMEOUT_READ;
                        default:return SpaceCloudRuntime.WaitReason.TIMEOUT;
                    }
                case HOST_LOOKUP:return SpaceCloudRuntime.WaitReason.HOST_LOOKUP;
                case CONNECTION:return SpaceCloudRuntime.WaitReason.CONNECTION;
                case SECURE_CONNECTION:return SpaceCloudRuntime.WaitReason.SECURE_CONNECTION;
                case TRANSFER:return SpaceCloudRuntime.WaitReason.TRANSFER;
                case RESPONSE:return SpaceCloudRuntime.WaitReason.RESPONSE;
                case HTTP_REJECTED:return SpaceCloudRuntime.WaitReason.HTTP_REJECTED;
            }
            return cancel.phase();
        }
        void work(){
            ScheduledFuture<?> deadline=null;
            ConnectivityManager m=app.getSystemService(ConnectivityManager.class);
            ConnectivityManager.NetworkCallback routeLoss=new ConnectivityManager.NetworkCallback(){
                @Override public void onAvailable(Network route){if(!route.equals(cancel.network))stop(Stop.NETWORK);}
                @Override public void onLost(Network route){if(route.equals(cancel.network))stop(Stop.NETWORK);}
                @Override public void onCapabilitiesChanged(Network route,NetworkCapabilities caps){
                    if(route.equals(cancel.network)&&!routeAllowed(caps,expected.unmetered))stop(Stop.NETWORK);
                }
                @Override public void onBlockedStatusChanged(Network route,boolean blocked){
                    if(blocked&&route.equals(cancel.network))stop(Stop.NETWORK);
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
                    m.registerDefaultNetworkCallback(routeLoss);
                    watching=true;
                }
                cancel.throwIfCancelled();
                boolean write=expected.writer&&expected.limit>0;
                long credentialBudget=profile.expiresAt-System.currentTimeMillis();
                if(write&&bufferedWriteAvailable(cancel.network,expected.generation))
                    cancel.enableBufferedWriteProbe(()->takeBufferedWrite(cancel.network,expected.generation));
                if(write&&credentialBudget>=PROGRESSING_WRITER_BUDGET){
                    CloudTransport.BulkRecovery retry=progressingBulkFor(cancel.network,expected.generation);
                    if(retry!=null)cancel.enableProgressingBulkRecovery(retry);
                }
                long writerBudget=cancel.useProgressingBulkRecovery()?PROGRESSING_WRITER_BUDGET:WRITER_BUDGET;
                long budget=Math.min(write?writerBudget:BUDGET,credentialBudget);
                if(budget<=0)throw new java.io.InterruptedIOException("Cloud key expired");
                deadline=CLOCK.schedule(()->stop(Stop.DEADLINE),budget,TimeUnit.MILLISECONDS);
                SpaceCloudConfig.mark(app,expected,SpaceCloudConfig.Status.SYNCING,null);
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
                }else{
                    CloudTransport.TimeoutInfo timeout=CloudTransport.timeoutInfo(failure);
                    if(timeout!=null&&timeout.bulk&&allowed(app,cancel.network,expected.unmetered)){
                        SLOW_BULK.set(new SlowBulk(cancel.network));
                        if(stopped==null&&!cancel.useProgressingBulkRecovery()){
                            if(timeout.eligibleForProgressingBulkRetry())rememberProgressingBulk(cancel.network,expected.generation);
                            else if(timeout.eligibleForBufferedWriteProbe())
                                rememberBufferedWrite(cancel.network,expected.generation);
                        }
                    }
                    if(stopped==null&&CloudTransport.temporaryFailure(failure)!=null&&allowed(app,cancel.network,expected.unmetered))
                        coolSmall(cancel.network,expected.generation);
                    SpaceCloudRuntime.WaitReason reason=stopped==Stop.DEADLINE?
                        SpaceCloudRuntime.WaitReason.DEADLINE:failureReason(failure);
                    CloudDiagnostic.Sample request=CloudTransport.requestDiagnostic(failure);
                    long verifiedCopyBytes=cancel.diagnostic.verifiedCopyBytes();
                    if(request!=null||verifiedCopyBytes>0)recordWaitDiagnostic(new WaitDiagnostic(
                        diagnosticScope(expected,cancel.network),reason,request,timeout==null?null:timeout.kind,
                        verifiedCopyBytes));
                    retry=SpaceCloudConfig.transientFailure(app,expected,reason);
                }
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
                    if(visible!=null)visible.finished(more,retry);
                    else if(jobFinished!=null)jobFinished.run();
                    else if(retry||more)again(app,expected,0,more?HEALTHY_CONTINUATION_DELAY_MS:FAILURE_RETRY_DELAY_MS);
                    SpaceCloudConfig.State current=SpaceCloudConfig.state(app);
                    if(current.generation.equals(expected.generation)&&!SpaceCloudConfig.sameNetwork(current,expected))
                        ensure(app,true); // old sockets and single writer have drained
                    else if(job!=null&&job.getJobId()==PERIODIC)ensure(app); // migrate a previously active periodic job
                    cancelInactive(app);
                    // RUNNING is not SharedPreferences state. A visible
                    // screen may already have rendered WAIT while the old
                    // socket was draining; repaint after releasing the lease.
                    notifyLeaseReleased();
                });
            }
        }
    }
}
