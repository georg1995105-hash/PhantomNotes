package pro.veor.notes;

import android.app.Activity;
import android.app.Instrumentation;
import android.app.job.JobInfo;
import android.app.job.JobScheduler;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.os.Looper;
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
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.KeyStore;
import java.security.spec.ECGenParameterSpec;
import java.util.Arrays;
import java.util.Collections;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import pro.veor.notes.cloudlab.CloudGrant;
import pro.veor.notes.cloudlab.CloudAdmission;
import pro.veor.notes.cloudlab.CloudEnrollment;
import pro.veor.notes.cloudlab.CloudEnrollmentTest;
import pro.veor.notes.cloudlab.CloudOwnerRecovery;
import pro.veor.notes.cloudlab.CloudRoster;

/** Disposable isolated app ID, no INTERNET permission, no production data/signing. */
public final class SpaceCloudAndroidTest extends Instrumentation {
    private boolean lifecycle,dispatch,network,retryUi;
    private static void yes(boolean condition,String reason){if(!condition)throw new AssertionError(reason);}
    @Override public void onCreate(Bundle args){
        super.onCreate(args);
        lifecycle=args!=null&&"true".equals(args.getString("lifecycle"));
        dispatch=args!=null&&"true".equals(args.getString("dispatch"));
        network=args!=null&&"true".equals(args.getString("network"));
        retryUi=args!=null&&"true".equals(args.getString("retryui"));
        start();
    }
    @Override public void onStart(){
        Bundle out=new Bundle();
        try{
            if(retryUi){proofRetryUi();out.putString("stream","\nPASS Android retry button refreshes after a failed background socket closes\n");}
            else if(network){proofNetwork();out.putString("stream","\nPASS Android mobile toggle closes old transport, preserves profile and updates JobScheduler\n");}
            else if(dispatch){proofDispatch();out.putString("stream","\nPASS Android actual sync button, continuous auto-on visible work and orphaned queue recovery\n");}
            else if(lifecycle){proofLifecycle();out.putString("stream","\nPASS Android JobService start, OS stop, transport cancellation, restart, pause\n");}
            else{proof();proofOwnerCustody();proofEnrollment();proofManagedEnrollment();out.putString("stream","\nPASS Android Keystore, consent, JobScheduler, paused settings, safe disconnect\n");}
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
    // This generated signer replaces only the public key in a disposable
    // no-INTERNET, test-only package. The real APK never contains this class.
    static KeyPair fixtureIssuer;
    private void proofEnrollment()throws Exception{
        Context app=fixture();phase("Passport and one-use HF card");
        KeyPairGenerator gen=KeyPairGenerator.getInstance("EC");gen.initialize(new ECGenParameterSpec("secp256r1"));
        fixtureIssuer=gen.generateKeyPair();
        SpaceCloudJobs.cancel(app);SpaceCloudConfig.forget(app);SpaceCloudBootstrap.cancel();
        String request=SpaceCloudBootstrap.request(app);
        CloudEnrollment.Passport target=CloudEnrollment.verifyRequest(request);
        String card=CloudEnrollmentTest.demo(target,fixtureIssuer,false,false,System.currentTimeMillis(),"fixture","fixture");
        yes(SpaceCloudBootstrap.preview(app,card).allocation==0,"read-only card changed role");
        yes(!SpaceCloudConfig.state(app).hasProfile(),"preview saved a grant");
        SpaceCloudBootstrap.importCard(app,card,SpaceCloudConfig.state(app));
        SpaceCloudConfig.State pending=SpaceCloudConfig.state(app);
        yes(!pending.enabled&&!pending.confirmed&&pending.hasProfile()&&!pending.writer,"unexpected activation");
        yes(SpaceHub.get(app).cloudOnly(),"LAN started at cloud enrollment");
        try(SpaceCloudRuntime.Profile p=SpaceCloudConfig.open(app,pending,false)){
            yes("fixture".equals(p.hf)&&"https://fixture.s3.hf.co/".equals(p.endpoint),"wrong HF endpoint");
            yes(!SpaceCloudEvidence.read(app,p,SpaceCloudOwnership.read(app,p)).protectedWriter,"invalid read proof");
        }
        try{SpaceCloudBootstrap.preview(app,card);throw new AssertionError("card replay");}catch(IOException denied){}
        String rotated=SpaceCloudBootstrap.request(app);
        yes(!CloudEnrollment.verifyRequest(rotated).mark().equals(target.mark()),"recipient not rotated");
        try{SpaceCloudBootstrap.preview(app,card);throw new AssertionError("card accepted by fresh key");}catch(IOException denied){}
        SpaceCloudBootstrap.cancel();SpaceCloudConfig.forget(app);
        phase("PASS real Android Keystore device passport, sealed card, scope, private grant and replay refusal");
    }
    private String managedCard(CloudEnrollment.Passport target,boolean writer)throws Exception{
        KeyPairGenerator gen=KeyPairGenerator.getInstance("EC");gen.initialize(new ECGenParameterSpec("secp256r1"));
        KeyPair owner=gen.generateKeyPair();
        byte[] seed=new byte[32];new java.security.SecureRandom().nextBytes(seed);
        String vault=CloudEnrollment.vaultId(seed),bucket="fixture-private",access="HFAKfixtureOnly";
        long share=1L<<20,at=System.currentTimeMillis(),expiry=at+CloudGrant.MANAGED_CARD_MS;
        byte[] signed=CloudRoster.sign(vault,1,2*share,Arrays.asList(
            new CloudRoster.Member(target.id,"Local",target.signing,writer?share:0),
            new CloudRoster.Member("00000000000000000000000000000001","Synthetic",gen.generateKeyPair().getPublic(),share)
        ),owner.getPrivate());
        CloudRoster.Verified roster=CloudRoster.verify(vault,1,owner.getPublic(),signed);
        byte[] grant=CloudGrant.makeManaged(vault,bucket,target.id,expiry,at,owner,signed,Collections.emptyMap());
        CloudAdmission.Scope scope=new CloudAdmission.Scope("fixture",bucket,vault,access,roster.fingerprint,
            writer?CloudAdmission.PROTECTED_WRITER:CloudAdmission.READ_ONLY);
        byte[] proof=CloudAdmission.signedManaged(scope,at,0,at,0,writer,fixtureIssuer.getPrivate());
        return CloudEnrollment.seal(target,"fixture",bucket,access,"fixture-only-non-live".getBytes(StandardCharsets.US_ASCII),
            seed,CloudGrant.fingerprint(owner.getPublic()),grant,proof,at,expiry,fixtureIssuer.getPrivate());
    }
    private void proofManagedEnrollment()throws Exception{
        Context app=fixture();phase("Managed credential and Android permission boundary");
        yes(!SpaceAuto.allowed(app),"fixture must not have shared files access");
        CloudEnrollment.Passport target=CloudEnrollment.verifyRequest(SpaceCloudBootstrap.request(app));
        String writer=managedCard(target,true);
        if(SpaceCloudBootstrap.writerAllowed(app))
            yes(SpaceCloudBootstrap.preview(app,writer).allocation==(1L<<20),"managed writer preview");
        try{
            SpaceCloudBootstrap.importCard(app,writer,SpaceCloudConfig.state(app));
            throw new AssertionError("writer accepted without Android permission");
        }catch(IOException expected){}
        yes(!SpaceCloudConfig.state(app).hasProfile(),"permission denial saved writer");
        String reader=managedCard(target,false);
        SpaceCloudBootstrap.Preview preview=SpaceCloudBootstrap.preview(app,reader);
        yes(preview.allocation==0&&preview.expiresAt==Long.MAX_VALUE&&!SpaceCloudConfig.state(app).hasProfile(),
            "managed preview activated or changed role");
        SpaceCloudBootstrap.importCard(app,reader,SpaceCloudConfig.state(app));
        SpaceCloudConfig.State pending=SpaceCloudConfig.state(app);
        yes(!pending.enabled&&!pending.confirmed&&pending.hasProfile()&&!pending.writer&&pending.expiresAt==Long.MAX_VALUE,
            "managed card enabled before live check");
        try(SpaceCloudRuntime.Profile p=SpaceCloudConfig.open(app,pending,false)){
            SpaceCloudOwnership.Trust trust=SpaceCloudOwnership.read(app,p);
            CloudAdmission.Proof proof=SpaceCloudEvidence.read(app,p,trust);
            yes(trust.grant.providerManaged&&proof.providerManaged&&!proof.protectedWriter&&p.maxBytes==0,
                "managed policy not restored");
        }
        yes(!SpaceCloudConfig.enableEnrolled(app,pending,0,true),"activated without an online read");
        try{SpaceCloudBootstrap.preview(app,reader);throw new AssertionError("v2 card replay");}catch(IOException denied){}
        SpaceCloudJobs.cancel(app);SpaceCloudConfig.forget(app);
        phase("PASS v2 Android import, no writer without files permission, sealed reader, no offline activation or replay");
    }
    private void proofOwnerCustody()throws Exception{
        fixture();phase("Portable owner into AndroidKeyStore and restore after signer deletion");
        final String vault="77777777777777777777777777777777",bucket="fixture-portable-owner";
        final String device="33333333333333333333333333333333",alias=SpaceCloudOwnerCustody.alias(vault);
        KeyStore android=KeyStore.getInstance("AndroidKeyStore");android.load(null);android.deleteEntry(alias);
        KeyPairGenerator generator=KeyPairGenerator.getInstance("EC");generator.initialize(new ECGenParameterSpec("secp256r1"));
        KeyPair member=generator.generateKeyPair();
        try(CloudOwnerRecovery.Prepared p=CloudOwnerRecovery.provision(vault,bucket)){
            byte[] kit=p.kit(),code=p.code();
            try{
                try(CloudOwnerRecovery.Opened owner=CloudOwnerRecovery.open(kit,code,vault,bucket,p.fingerprint)){
                    SpaceCloudOwnerCustody.install(vault,owner);
                }
                KeyPair original=SpaceCloudOwnerCustody.find(vault);
                yes(original!=null&&original.getPrivate().getEncoded()==null,"imported Android owner is exportable");
                byte[] roster=CloudRoster.sign(vault,9,0,Collections.singletonList(
                    new CloudRoster.Member(device,"Synthetic reader",member.getPublic(),0)),original.getPrivate());
                String pin=CloudRoster.verify(vault,9,original.getPublic(),roster).fingerprint;
                android.deleteEntry(alias);yes(SpaceCloudOwnerCustody.find(vault)==null,"fixture still had owner key before restore");
                try(CloudOwnerRecovery.Opened restored=CloudOwnerRecovery.open(kit,code,vault,bucket,p.fingerprint)){
                    restored.verifyCheckpoint(roster,9,pin);SpaceCloudOwnerCustody.install(vault,restored);
                }
                KeyPair same=SpaceCloudOwnerCustody.find(vault);
                yes(same!=null&&same.getPrivate().getEncoded()==null&&CloudGrant.fingerprint(same.getPublic()).equals(p.fingerprint),
                    "restored Android owner changed identity or can be exported");
                long now=System.currentTimeMillis();
                byte[] invite=CloudGrant.make(vault,bucket,device,now+60000,now,same,roster);
                yes(CloudGrant.verify(invite,vault,bucket,device,member.getPublic(),p.fingerprint,9,now).roster.epoch==9,
                    "Keystore restored signer cannot issue for the existing archive");
                try(CloudOwnerRecovery.Prepared unrelated=CloudOwnerRecovery.provision(vault,bucket)){
                    byte[] wrongCode=unrelated.code();
                    try(CloudOwnerRecovery.Opened wrong=CloudOwnerRecovery.open(unrelated.kit(),wrongCode,vault,bucket,unrelated.fingerprint)){
                        try{SpaceCloudOwnerCustody.install(vault,wrong);throw new AssertionError("overwrote prior owner signer");}
                        catch(IOException expected){}
                    }finally{Arrays.fill(wrongCode,(byte)0);}
                }
                yes(CloudGrant.fingerprint(SpaceCloudOwnerCustody.find(vault).getPublic()).equals(p.fingerprint),"failed attempt changed owner");
            }finally{Arrays.fill(code,(byte)0);Arrays.fill(kit,(byte)0);}
        }finally{android.deleteEntry(alias);}
        phase("PASS portable owner restore with unchanged restricted AndroidKeyStore signer");
    }
    private static View visibleText(View root,String text){
        if(!root.isShown())return null;
        if(root instanceof TextView&&text.contentEquals(((TextView)root).getText()))return root;
        if(root instanceof ViewGroup){
            ViewGroup group=(ViewGroup)root;
            for(int i=0;i<group.getChildCount();i++){
                View found=visibleText(group.getChildAt(i),text);
                if(found!=null)return found;
            }
        }
        return null;
    }
    private void proofPicker(Context app)throws Exception{
        phase("One tap from first-use screen to the document picker");
        android.content.IntentFilter filter=new android.content.IntentFilter(Intent.ACTION_OPEN_DOCUMENT);
        filter.addCategory(Intent.CATEGORY_OPENABLE);
        filter.addDataType("*/*");
        ActivityMonitor picker=addMonitor(filter,new ActivityResult(Activity.RESULT_CANCELED,null),true);
        FutureTask<Void> flow=new FutureTask<>(()->{
            Activity a=startActivitySync(new Intent(app,SpaceCloudSettings.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            runOnMainSync(()->{
                try{
                    View root=a.getWindow().getDecorView(),action=visibleText(root,"Подключить облако");
                    yes(visibleText(root,"Облако не подключено")!=null,"missing empty state");
                    yes(visibleText(root,"Настройки подключения")==null,"enrollment shows connected tools");
                    yes(action!=null&&action.isEnabled()&&action.performClick(),"missing first-use action");
                    yes(picker.getHits()==1,"primary button did not directly open the document picker");
                }finally{a.finish();}
            });
            return null;
        });
        Thread screen=new Thread(flow,"FixtureCloudPicker");screen.setDaemon(true);screen.start();
        try{flow.get(60,TimeUnit.SECONDS);}finally{removeMonitor(picker);}
    }
    private void proof()throws Exception{
        Context app=fixture();
        phase("Keystore and sealed profile");SpaceCloudConfig.forget(app);
        JobScheduler scheduler=app.getSystemService(JobScheduler.class);
        SpaceCloudJobs.cancel(app);SpaceCloudJobs.ensure(app);
        yes(scheduler.getPendingJob(SpaceCloudJobs.PERIODIC)==null,"default scheduled a job");
        proofPicker(app);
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
            yes(!SpaceCloudConfig.enable(app,SpaceCloudConfig.state(app),1L<<20,true,true,true),
                "legacy exact flags minted write authority");
            yes(SpaceCloudConfig.enableViewer(app,SpaceCloudConfig.state(app),true),"view mode depended on write quote");
            SpaceCloudConfig.State view=SpaceCloudConfig.state(app);
            yes(view.enabled&&view.viewerOnly&&view.limit==0,"view-only mode provisioned a write budget");
            try(SpaceCloudRuntime.Profile opened=SpaceCloudConfig.open(app,view,true)){
                yes(opened.maxBytes==0,"viewer using writer credentials had write quota");
            }
            SpaceCloudConfig.pause(app);
            s=SpaceCloudConfig.state(app);
            pro.veor.notes.cloudlab.CloudAdmission.Scope scope=new pro.veor.notes.cloudlab.CloudAdmission.Scope(
                p.bucket,p.vaultId,p.accessKey,String.format("%064d",1),pro.veor.notes.cloudlab.CloudAdmission.PROTECTED_WRITER);
            java.security.KeyPairGenerator keys=java.security.KeyPairGenerator.getInstance("EC");
            keys.initialize(256);java.security.KeyPair issuer=keys.generateKeyPair();
            long clock=System.currentTimeMillis(),allowance=4L<<20;
            long late=clock+31*60_000;
            byte[] old=pro.veor.notes.cloudlab.CloudAdmission.signed(scope,clock-31*60_000,clock+3600_000,
                clock-31*60_000,0,true,true,issuer.getPrivate());
            pro.veor.notes.cloudlab.CloudAdmission.Proof expiredQuote=pro.veor.notes.cloudlab.CloudAdmission.verify(old,scope,issuer.getPublic(),clock);
            SpaceCloudConfig.recordCheck(app,s,new SpaceCloudRuntime.Plan(1,7,9,0,
                pro.veor.notes.cloudlab.CloudAdmission.estimate(expiredQuote,true,java.util.Collections.singletonList(7L),
                    0,allowance,4*allowance,clock)));
            yes(!SpaceCloudConfig.enable(app,SpaceCloudConfig.state(app),1L<<20,true,true,true),
                "expired quote was used for initial agreement");
            s=SpaceCloudConfig.state(app);
            byte[] accepted=pro.veor.notes.cloudlab.CloudAdmission.signed(scope,clock,clock+3600_000,clock,0,true,true,issuer.getPrivate());
            pro.veor.notes.cloudlab.CloudAdmission.Proof receipt=pro.veor.notes.cloudlab.CloudAdmission.verify(accepted,scope,issuer.getPublic(),clock);
            pro.veor.notes.cloudlab.CloudAdmission.Plan quote=pro.veor.notes.cloudlab.CloudAdmission.estimate(
                receipt,true,java.util.Collections.singletonList(7L),0,allowance,4*allowance,clock);
            SpaceCloudConfig.recordCheck(app,s,new SpaceCloudRuntime.Plan(1,7,9,0,quote));
            s=SpaceCloudConfig.state(app);
            yes(!SpaceCloudConfig.enable(app,s,1L<<20,true,false,true),"unconfirmed tariff enabled writes");
            yes(!SpaceCloudConfig.enable(app,s,0,true,true,true),"unbounded writes enabled");
            yes(!SpaceCloudConfig.enable(app,s,1L<<20,true,true,false),"unresolved disclosed key enabled writes");
            yes(!SpaceCloudConfig.enable(app,s,4096,true,true,true),"limit below conservative billed forecast");
            yes(!SpaceCloudConfig.enable(app,s,5L<<20,true,true,true),"limit exceeds allocation");
            SpaceCloudConfig.State live;
            // This block injects state transitions directly. Do not let a real
            // job open the same synthetic profile between those assertions.
            // proofLifecycle independently exercises the real scheduled worker.
            phase("Android scheduling constraints, retry limit and pause");
            try{
                synchronized(SpaceCloudConfig.class){
                    yes(SpaceCloudConfig.enable(app,s,1L<<20,true,true,true),"valid scope not activated");
                    live=SpaceCloudConfig.state(app);
                    try{
                        yes(live.enabled&&!SpaceCloudConfig.same(app,s),"epoch unchanged");
                        yes(SpaceCloudConfig.writerApproved(live,live.generation,1L<<20,allowance,receipt,late),
                            "same user-approved budget did not survive expired quote");
                        yes(!SpaceCloudConfig.writerApproved(live,live.generation,2L<<20,allowance,receipt,late)&&
                            !SpaceCloudConfig.writerApproved(live,live.generation,1L<<20,allowance+1,receipt,late)&&
                            !SpaceCloudConfig.writerApproved(live,s.generation,1L<<20,allowance,receipt,late),
                            "changed writer generation/limit/allocation reused consent");
                        SpaceCloudJobs.ensure(app);
                        JobInfo job=scheduler.getPendingJob(SpaceCloudJobs.PERIODIC);
                        yes(job!=null&&job.isPersisted()&&job.isPeriodic()&&job.isRequireBatteryNotLow()&&job.isRequireStorageNotLow(),
                            "unexpected scheduler constraints");
                        android.net.NetworkRequest request=job.getRequiredNetwork();
                        yes(request!=null&&request.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET)
                                &&request.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
                                &&!request.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_NOT_VPN),
                            "not an unmetered VPN-capable job");
                        yes(live.automatic&&SpaceCloudConfig.setAutomatic(app,live,false),"default or opt-out broken");
                        SpaceCloudConfig.State manual=SpaceCloudConfig.state(app);
                        yes(!manual.automatic&&SpaceCloudConfig.active(app,live)&&SpaceCloudConfig.canBatch(app,manual)
                            &&!SpaceCloudConfig.canAutomaticallyBatch(app,manual)&&manual.id.equals(live.id)
                            &&manual.generation.equals(live.generation)&&manual.expiresAt==live.expiresAt,
                            "opt-out changed profile, expiry or manual admission");
                        yes(SpaceCloudConfig.writerApproved(manual,live.generation,1L<<20,allowance,receipt,late),
                            "opt-out reset signed writer approval");
                        try(SpaceCloudRuntime.Profile same=SpaceCloudConfig.open(app,manual,true)){
                            yes(Arrays.equals(same.secret,secret),"opt-out modified the encrypted profile");
                        }
                        SpaceCloudJobs.ensure(app);
                        yes(noCloudJobs(scheduler)&&!SpaceCloudJobs.automaticForeground(app,()->{}),"hidden automatic launch while opted out");
                        yes(SpaceCloudConfig.setAutomatic(app,manual,true)
                            &&!SpaceCloudConfig.canAutomaticallyBatch(app,live)
                            &&SpaceCloudConfig.canAutomaticallyBatch(app,SpaceCloudConfig.state(app))
                            &&scheduler.getPendingJob(SpaceCloudJobs.PERIODIC)!=null,"opt-in failed to restore fresh scheduling");
                        SpaceCloudConfig.progress(app,live,new SpaceCloudRuntime.Progress(2,7,8192));
                        yes(SpaceCloudConfig.state(app).completed==2&&SpaceCloudConfig.state(app).transferred==8192,
                            "checkpoint progress lost");
                        for(int i=1;i<=SpaceCloudConfig.MAX_RETRIES;i++)
                            yes(SpaceCloudConfig.transientFailure(app,live,SpaceCloudRuntime.WaitReason.COPY)==(i<SpaceCloudConfig.MAX_RETRIES),"bad retry bound");
                        SpaceCloudConfig.State held=SpaceCloudConfig.state(app);
                        yes(!SpaceCloudConfig.canBatch(app,live)&&SpaceCloudConfig.active(app,live),"hold did not keep profile active and stop work");
                        yes(held.held&&held.failures==SpaceCloudConfig.MAX_RETRIES,"incorrect retained failure count");
                        yes(held.waitReason==SpaceCloudRuntime.WaitReason.COPY,"wrong retained retry reason: "+held.waitReason);
                        yes(SpaceCloudConfig.retry(app,live)&&SpaceCloudConfig.canBatch(app,live),"explicit retry didn't reset hold");
                    }finally{SpaceCloudConfig.pause(app);}
                }
            }finally{SpaceCloudJobs.cancel(app);}
            yes(!SpaceCloudConfig.active(app,live)&&scheduler.getPendingJob(SpaceCloudJobs.PERIODIC)==null,"pause still active");
            try(SpaceCloudRuntime.Profile denied=SpaceCloudConfig.open(app,live,true)){throw new AssertionError("old work admitted");}
            catch(IOException expected){}
            phase("Paused settings allow screenshots");
            FutureTask<Void> window=new FutureTask<>(()->{
                Activity a=startActivitySync(new Intent(app,SpaceCloudSettings.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                runOnMainSync(()->{
                    yes((a.getWindow().getAttributes().flags&WindowManager.LayoutParams.FLAG_SECURE)==0,"ordinary cloud settings block screenshots");
                    View root=a.getWindow().getDecorView();
                    yes(visibleText(root,"На паузе")!=null&&visibleText(root,"Включить автозагрузку")!=null,"paused UI state missing");
                    yes(visibleText(root,"Автосинхронизация")!=null,"automatic switch is not visible on the main cloud screen");
                    View options=visibleText(root,"Настройки подключения");
                    yes(options!=null&&visibleText(root,"Создать новый код устройства")==null
                        &&visibleText(root,"Принять новый файл подключения")==null,"advanced connection tools not folded");
                    options.performClick();
                    yes(visibleText(root,"Создать новый код устройства")!=null
                        &&visibleText(root,"Принять новый файл подключения")!=null,"advanced connection tools missing");
                    a.finish();
                });
                return null;
            });
            Thread screen=new Thread(window,"FixturePausedSettings");screen.setDaemon(true);screen.start();
            window.get(60,TimeUnit.SECONDS);
            SpaceCloudConfig.State paused=SpaceCloudConfig.state(app);
            yes(SpaceCloudConfig.enable(app,paused,1L<<20,true,true,true),"can't resume a valid profile");
            SpaceCloudConfig.State liveAgain=SpaceCloudConfig.state(app);
            SpaceCloudConfig.blocked(app,liveAgain,SpaceCloudRuntime.Blocked.Reason.ACCESS);
            yes(!SpaceCloudConfig.active(app,liveAgain)
                &&SpaceCloudConfig.state(app).status==SpaceCloudConfig.Status.UNAUTHORIZED,"a revoked key would retry");
            phase("Revoked access and local-only disconnect");
            yes(SpaceCloudConfig.setAutomatic(app,SpaceCloudConfig.state(app),false),"cannot save local opt-out");
            SpaceCloudConfig.forget(app);
            yes(!file.exists()&&!SpaceCloudConfig.state(app).hasProfile()&&!SpaceCloudConfig.state(app).automatic,
                "disconnect retained credentials or forgot the local opt-out");
            yes(!SpaceCloudConfig.recordCheck(app,live,new SpaceCloudRuntime.Plan(1,7,9,1,true,true)),"late check restored profile");
        }
        phase("Actual wall-clock expiry refuses opening and scheduling");
        try(SpaceCloudRuntime.Profile shortGrant=new SpaceCloudRuntime.Profile("fixture-bucket","fixture-expiry-key",
                secret,seed,false,false,0,"",System.currentTimeMillis()+8_000)){
            SpaceCloudConfig.save(app,shortGrant);
            SpaceCloudConfig.State pending=SpaceCloudConfig.state(app);
            yes(!pending.automatic,"new connection unexpectedly enabled background sync");
            until(pending::expired,"test key did not expire");
            try(SpaceCloudRuntime.Profile denied=SpaceCloudConfig.open(app,pending,false)){
                throw new AssertionError("expired key decrypted for settings check");
            }catch(IOException expected){}
            yes(!SpaceCloudConfig.enable(app,pending,0,false,false,false),"expired key enabled");
            SpaceCloudJobs.ensure(app);
            yes(scheduler.getPendingJob(SpaceCloudJobs.PERIODIC)==null,"expired grant scheduled a job");
        }finally{SpaceCloudConfig.forget(app);}
    }
    private void proofNetwork()throws Exception{
        Context app=fixture();
        until(()->SpaceCloudJobs.activeNetwork(app,true)!=null,"fixture needs a validated unmetered Android network");
        SpaceCloudJobs.cancel(app);SpaceCloudConfig.forget(app);
        JobScheduler scheduler=app.getSystemService(JobScheduler.class);
        CountDownLatch oldStarted=new CountDownLatch(1),oldClosed=new CountDownLatch(1),renewed=new CountDownLatch(1);
        AtomicInteger batches=new AtomicInteger();
        SpaceCloudRuntime.install(new SpaceCloudRuntime.Backend(){
            @Override public SpaceCloudRuntime.Plan inspect(Context ignored,SpaceCloudRuntime.Profile p,SpaceCloudRuntime.Cancel c){
                throw new AssertionError("changing network policy must not reconnect or inspect");
            }
            @Override public SpaceCloudRuntime.Result sync(Context ignored,SpaceCloudRuntime.Profile p,SpaceCloudRuntime.Cancel c,
                                                             boolean mayUpload,long nanos)throws IOException{
                int n=batches.incrementAndGet();
                yes(c.network!=null&&c.network.equals(SpaceCloudJobs.activeNetwork(app,p.unmetered)),
                    "wrong bound Android route");
                if(n==1){
                    yes(p.unmetered,"default allowed metered");
                    Runnable stop=c.watch(oldClosed::countDown);
                    try{oldStarted.countDown();awaitTransportClose(oldClosed,c);}finally{stop.run();}
                }
                yes(n==2&&!p.unmetered,"duplicate or stale background policy");
                renewed.countDown();
                return new SpaceCloudRuntime.Result(SpaceCloudRuntime.Outcome.DONE,null);
            }
        });
        String job=app.getPackageName()+" "+SpaceCloudJobs.FIRST;
        byte[] secret="read-only-android-fixture-secret".getBytes(StandardCharsets.US_ASCII);
        try(SpaceCloudRuntime.Profile p=new SpaceCloudRuntime.Profile("fixture-bucket","fixture-read-key",secret,new byte[32],
                false,true,0,"",System.currentTimeMillis()+3600_000)){
            SpaceCloudConfig.save(app,p);
            yes(SpaceCloudConfig.setAutomatic(app,SpaceCloudConfig.state(app),true),"unable to enable automatic policy");
            SpaceCloudConfig.State pending=SpaceCloudConfig.state(app);
            SpaceCloudConfig.recordCheck(app,pending,new SpaceCloudRuntime.Plan(10,0,0,0,false,true));
            yes(SpaceCloudConfig.enable(app,pending,0,true,false,false),"fixture activation denied");
            SpaceCloudConfig.State active=SpaceCloudConfig.state(app);
            android.content.ComponentName service=new android.content.ComponentName(app,SpaceCloudJobs.class);
            android.net.NetworkRequest oldRoute=new android.net.NetworkRequest.Builder()
                .addCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .addCapability(android.net.NetworkCapabilities.NET_CAPABILITY_VALIDATED)
                .removeCapability(android.net.NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
                .addCapability(android.net.NetworkCapabilities.NET_CAPABILITY_NOT_METERED).build();
            android.net.NetworkRequest oldNoVpn=new android.net.NetworkRequest.Builder()
                .addCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .addCapability(android.net.NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
                .addCapability(android.net.NetworkCapabilities.NET_CAPABILITY_NOT_METERED).build();
            // The one-argument periodic builder puts this synthetic job in
            // flex immediately and can dispatch it before migration. Reproduce
            // the shipped 15m/5m shape and keep it definitely idle here.
            JobInfo periodic=new JobInfo.Builder(SpaceCloudJobs.PERIODIC,service).setPeriodic(15*60_000L,5*60_000L)
                .setRequiresDeviceIdle(true).setPersisted(true).setRequiredNetwork(oldRoute).build();
            JobInfo first=new JobInfo.Builder(SpaceCloudJobs.FIRST,service).setMinimumLatency(15_000L)
                .setPersisted(true).setRequiredNetwork(oldRoute).build();
            JobInfo followup=new JobInfo.Builder(SpaceCloudJobs.FOLLOWUP,service).setMinimumLatency(180_000L)
                .setPersisted(true).setRequiredNetwork(oldNoVpn).build();
            yes(scheduler.schedule(periodic)==JobScheduler.RESULT_SUCCESS&&scheduler.schedule(first)==JobScheduler.RESULT_SUCCESS
                &&scheduler.schedule(followup)==JobScheduler.RESULT_SUCCESS,"unable to persist old cloud jobs");
            yes(SpaceCloudConfig.transientFailure(app,active,SpaceCloudRuntime.WaitReason.SERVER)
                &&SpaceCloudConfig.transientFailure(app,active,SpaceCloudRuntime.WaitReason.SERVER),"fixture retry setup");
            SpaceCloudJobs.ensure(app);
            for(int id:new int[]{SpaceCloudJobs.PERIODIC,SpaceCloudJobs.FIRST,SpaceCloudJobs.FOLLOWUP}){
                JobInfo fresh=scheduler.getPendingJob(id);
                android.net.NetworkRequest required=fresh==null?null:fresh.getRequiredNetwork();
                yes(required!=null&&fresh.isPersisted()&&required.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET)
                    &&required.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
                    &&!required.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_VALIDATED)
                    &&!required.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_NOT_VPN),
                    "old owned network request survived migration: id="+id+" prior="+
                    (id==SpaceCloudJobs.FOLLOWUP?oldNoVpn:oldRoute)+" pending="+required+" persisted="+
                    (fresh!=null&&fresh.isPersisted())+" delay="+(fresh==null?-1:fresh.getMinLatencyMillis())+
                    " started="+batches.get()+" active="+SpaceCloudJobs.running(active));
                if(id!=SpaceCloudJobs.PERIODIC)
                    yes(fresh.getMinLatencyMillis()==(id==SpaceCloudJobs.FIRST?120_000L:180_000L),
                        "existing retry shortened on upgrade: id="+id+" pending="+fresh.getMinLatencyMillis());
            }
            yes(batches.get()==0&&SpaceCloudConfig.state(app).failures==2,"upgrade bypassed true failure delay");
            phase("PASS known persisted Android jobs had their legacy network replaced without reducing backoff");
            scheduler.cancel(SpaceCloudJobs.FIRST);scheduler.cancel(SpaceCloudJobs.FOLLOWUP);
            SpaceCloudConfig.mark(app,active,SpaceCloudConfig.Status.DONE,null);
            Activity settings=startActivitySync(new Intent(app,SpaceCloudSettings.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            try{
                yes(SpaceCloudJobs.foreground(app,()->{}),"fixture foreground unavailable");
                yes(oldStarted.await(15,TimeUnit.SECONDS),"old route did not start");
                runOnMainSync(()->{
                    View toggle=visibleText(settings.getWindow().getDecorView(),"Разрешить мобильную сеть");
                    yes(toggle instanceof android.widget.Switch&&!((android.widget.Switch)toggle).isChecked()&&toggle.performClick(),
                        "default mobile permission or actual toggle");
                });
                yes(oldClosed.await(15,TimeUnit.SECONDS),"policy did not close the old live transport");
                until(()->!SpaceCloudConfig.state(app).unmetered,"policy not committed");
                SpaceCloudConfig.State newPolicy=SpaceCloudConfig.state(app);
                yes(newPolicy.enabled&&SpaceCloudConfig.active(app,active)&&active.id.equals(newPolicy.id)
                        &&active.generation.equals(newPolicy.generation)&&active.expiresAt==newPolicy.expiresAt
                        &&active.approvedGeneration.equals(newPolicy.approvedGeneration)&&active.proof.equals(newPolicy.proof)
                        &&!SpaceCloudConfig.canBatch(app,active)&&SpaceCloudConfig.canBatch(app,newPolicy),
                    "network policy changed the profile or left the old lease eligible");
                try(SpaceCloudRuntime.Profile same=SpaceCloudConfig.open(app,newPolicy,true)){
                    yes(!same.unmetered&&Arrays.equals(secret,same.secret),"network policy changed stored credentials");
                }
                until(()->{
                    JobInfo next=scheduler.getPendingJob(SpaceCloudJobs.PERIODIC);
                    return next!=null&&next.getRequiredNetwork()!=null
                        &&!next.getRequiredNetwork().hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
                        &&!next.getRequiredNetwork().hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_NOT_METERED);
                },"scheduler retained the old metered/VPN restrictions");
                if(!renewed.await(4,TimeUnit.SECONDS))shell("cmd jobscheduler run -f -u current "+job);
                yes(renewed.await(15,TimeUnit.SECONDS),"new policy did not dispatch resumed automatic work");
                until(()->!SpaceCloudJobs.running(newPolicy)&&scheduler.getPendingJob(SpaceCloudJobs.FIRST)==null,"new route not fully finished");
                yes(batches.get()==2&&SpaceCloudConfig.state(app).failures==0,"policy swap leaked work or consumed failure");
                yes(SpaceCloudConfig.setAutomatic(app,newPolicy,false),"unable to restore manual-only fixture");
                yes(!SpaceCloudConfig.setUnmetered(app,active,true),"stale network UI state could change current setting");
                yes(SpaceCloudConfig.setUnmetered(app,SpaceCloudConfig.state(app),true)&&noCloudJobs(scheduler),
                    "new metering policy opted a manual-only device into background work");
                SpaceCloudConfig.pause(app);
                SpaceCloudConfig.State oldDialog=SpaceCloudConfig.state(app);
                yes(SpaceCloudConfig.setUnmetered(app,oldDialog,false)
                    &&!SpaceCloudConfig.enableViewer(app,oldDialog,true)&&!SpaceCloudConfig.enableEnrolled(app,oldDialog,0,true)
                    &&!SpaceCloudConfig.state(app).enabled&&!SpaceCloudConfig.state(app).unmetered&&noCloudJobs(scheduler),
                    "a stale paused activation dialog overwrote the newly approved network setting");
            }finally{runOnMainSync(settings::finish);}
        }finally{SpaceCloudJobs.cancel(app);SpaceCloudConfig.forget(app);}
    }

    private void proofDispatch()throws Exception{
        Context app=fixture();
        until(()->SpaceCloudJobs.activeNetwork(app,false)!=null,"fixture needs a validated Android network (no provider call)");
        SpaceCloudJobs.cancel(app);SpaceCloudConfig.forget(app);
        JobScheduler scheduler=app.getSystemService(JobScheduler.class);
        CountDownLatch repair=new CountDownLatch(1),visibleThird=new CountDownLatch(1),
            visibleClosed=new CountDownLatch(1),handover=new CountDownLatch(1);
        AtomicInteger batches=new AtomicInteger();
        SpaceCloudRuntime.install(new SpaceCloudRuntime.Backend(){
            @Override public SpaceCloudRuntime.Plan inspect(Context ignored,SpaceCloudRuntime.Profile p,SpaceCloudRuntime.Cancel c){
                throw new AssertionError("manual sync ran account check");
            }
            @Override public SpaceCloudRuntime.Result sync(Context ignored,SpaceCloudRuntime.Profile p,SpaceCloudRuntime.Cancel c,
                                                             boolean mayUpload,long nanos)throws IOException{
                int n=batches.incrementAndGet();
                if(n==1)repair.countDown();
                if(n>=2&&n<=4){
                    yes(c.refreshCatalog()==(n==2),"wrong first or continued manual refresh");
                    c.report(new SpaceCloudRuntime.Progress(72+n,773,64*n));
                    if(n!=4)return new SpaceCloudRuntime.Result(SpaceCloudRuntime.Outcome.CONTINUE,null);
                    Runnable stop=c.watch(visibleClosed::countDown);
                    try{visibleThird.countDown();awaitTransportClose(visibleClosed,c);}finally{stop.run();}
                }
                if(n==5)handover.countDown();
                yes(n==1||n==5,"unexpected duplicate queue dispatch");
                return new SpaceCloudRuntime.Result(SpaceCloudRuntime.Outcome.DONE,null);
            }
        });
        String job=app.getPackageName()+" "+SpaceCloudJobs.FIRST;
        try(SpaceCloudRuntime.Profile p=new SpaceCloudRuntime.Profile("fixture-bucket","fixture-read-key",
                "read-only-android-fixture-secret".getBytes(StandardCharsets.US_ASCII),new byte[32],false,false,0,"",
                System.currentTimeMillis()+3600_000)){
            SpaceCloudConfig.save(app,p);
            yes(SpaceCloudConfig.setAutomatic(app,SpaceCloudConfig.state(app),true),"unable to enable automatic policy");
            SpaceCloudConfig.State pending=SpaceCloudConfig.state(app);
            SpaceCloudConfig.recordCheck(app,pending,new SpaceCloudRuntime.Plan(773,0,0,0,false,true));
            yes(SpaceCloudConfig.enable(app,pending,0,false,false,false),"fixture activation denied");
            SpaceCloudConfig.State active=SpaceCloudConfig.state(app);
            JobInfo periodic=new JobInfo.Builder(SpaceCloudJobs.PERIODIC,new android.content.ComponentName(app,SpaceCloudJobs.class))
                .setPeriodic(15*60_000L).setRequiresDeviceIdle(true).build();
            yes(scheduler.schedule(periodic)==JobScheduler.RESULT_SUCCESS,"fixture periodic not installed");
            SpaceCloudConfig.mark(app,active,SpaceCloudConfig.Status.SCHEDULED,null);
            yes(scheduler.getPendingJob(SpaceCloudJobs.FIRST)==null,"initial continuation not missing");
            SpaceCloudJobs.ensure(app);
            if(!repair.await(3,TimeUnit.SECONDS))shell("cmd jobscheduler run -f -u current "+job);
            yes(repair.await(15,TimeUnit.SECONDS),"healthy pending work lost behind a persisted periodic job");
            until(()->!SpaceCloudJobs.running(active)&&scheduler.getPendingJob(SpaceCloudJobs.FIRST)==null
                  &&SpaceCloudConfig.state(app).status==SpaceCloudConfig.Status.DONE,"repaired job not fully acknowledged");
            Activity settings=startActivitySync(new Intent(app,SpaceCloudSettings.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            try{
                runOnMainSync(()->{
                    View sync=visibleText(settings.getWindow().getDecorView(),"Синхронизировать сейчас");
                    yes(sync!=null&&sync.isEnabled()&&sync.performClick(),"actual sync button unavailable");
                });
                yes(visibleThird.await(10,TimeUnit.SECONDS),"explicit button fell back to the Android queue after its first slice");
                until(()->SpaceCloudConfig.state(app).completed==76,"live progress lagged behind its running slice");
                yes(scheduler.getPendingJob(SpaceCloudJobs.FIRST)==null&&scheduler.getPendingJob(SpaceCloudJobs.FOLLOWUP)==null,
                    "manual screen queued a competing one-shot");
                phase("PASS real Settings button with auto ON consumes three slices and reports progress without a JobScheduler wake");
            }finally{runOnMainSync(settings::finish);}
            yes(visibleClosed.await(15,TimeUnit.SECONDS),"leaving Settings kept its transport");
            if(!handover.await(4,TimeUnit.SECONDS))shell("cmd jobscheduler run -f -u current "+job);
            yes(handover.await(15,TimeUnit.SECONDS),"closing Settings did not leave the opted-in automatic queue eligible");
            until(()->!SpaceCloudJobs.running(active)&&scheduler.getPendingJob(SpaceCloudJobs.FIRST)==null,
                "automatic handover did not release its lease");
            yes(SpaceCloudConfig.transientFailure(app,active,SpaceCloudRuntime.WaitReason.SERVER),"fixture WAIT");
            SpaceCloudJobs.ensure(app);
            yes(scheduler.getPendingJob(SpaceCloudJobs.FIRST)==null&&scheduler.getPendingJob(SpaceCloudJobs.FOLLOWUP)==null,
                "opening Settings bypassed actual failure backoff");
            phase("PASS close drains the manual lease before automatic resumption; true failure does not fast-dispatch");
        }finally{SpaceCloudJobs.cancel(app);SpaceCloudConfig.forget(app);}
    }

    private void proofRetryUi()throws Exception{
        Context app=fixture();
        until(()->SpaceCloudJobs.activeNetwork(app,false)!=null,"fixture needs a validated Android network but never uses provider");
        SpaceCloudJobs.cancel(app);SpaceCloudConfig.forget(app);
        JobScheduler scheduler=app.getSystemService(JobScheduler.class);
        CountDownLatch started=new CountDownLatch(1),failNow=new CountDownLatch(1),
            draining=new CountDownLatch(1),releaseDrain=new CountDownLatch(1),retried=new CountDownLatch(1);
        AtomicInteger runs=new AtomicInteger();
        SpaceCloudRuntime.install(new SpaceCloudRuntime.Backend(){
            @Override public SpaceCloudRuntime.Plan inspect(Context x,SpaceCloudRuntime.Profile p,SpaceCloudRuntime.Cancel c){
                throw new AssertionError("retry must not re-enroll or inspect the account");
            }
            @Override public SpaceCloudRuntime.Result sync(Context x,SpaceCloudRuntime.Profile p,SpaceCloudRuntime.Cancel c,
                boolean mayUpload,long nanos)throws IOException{
                int n=runs.incrementAndGet();
                if(n==1){
                    c.watch(()->{
                        draining.countDown();
                        try{releaseDrain.await(14,TimeUnit.SECONDS);}catch(InterruptedException stopped){Thread.currentThread().interrupt();}
                    });
                    started.countDown();
                    try{if(!failNow.await(15,TimeUnit.SECONDS))throw new IOException("fixture did not start failure");}
                    catch(InterruptedException stopped){Thread.currentThread().interrupt();throw new IOException(stopped);}
                    c.phase(SpaceCloudRuntime.WaitReason.TIMEOUT);
                    return new SpaceCloudRuntime.Result(SpaceCloudRuntime.Outcome.WAIT,null);
                }
                yes(n==2&&c.refreshCatalog(),"retry did not start one visible manual lease");
                retried.countDown();
                return new SpaceCloudRuntime.Result(SpaceCloudRuntime.Outcome.DONE,null);
            }
        });
        try(SpaceCloudRuntime.Profile p=new SpaceCloudRuntime.Profile("fixture-bucket","fixture-read-key",
                "read-only-android-fixture-secret".getBytes(StandardCharsets.US_ASCII),new byte[32],false,false,0,"",
                System.currentTimeMillis()+3600_000)){
            SpaceCloudConfig.save(app,p);
            yes(SpaceCloudConfig.setAutomatic(app,SpaceCloudConfig.state(app),true),"enable automatic fixture only");
            SpaceCloudConfig.State pending=SpaceCloudConfig.state(app);
            SpaceCloudConfig.recordCheck(app,pending,new SpaceCloudRuntime.Plan(775,0,0,0,false,true));
            yes(SpaceCloudConfig.enable(app,pending,0,false,false,false),"enable fixture profile");
            SpaceCloudConfig.State active=SpaceCloudConfig.state(app);
            JobInfo periodic=new JobInfo.Builder(SpaceCloudJobs.PERIODIC,new android.content.ComponentName(app,SpaceCloudJobs.class))
                .setPeriodic(15*60_000L,5*60_000L).setRequiresDeviceIdle(true).build();
            yes(scheduler.schedule(periodic)==JobScheduler.RESULT_SUCCESS,"fixture periodic not installed");
            SpaceCloudConfig.mark(app,active,SpaceCloudConfig.Status.DONE,null);
            Activity settings=startActivitySync(new Intent(app,SpaceCloudSettings.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            try{
                SpaceCloudConfig.mark(app,active,SpaceCloudConfig.Status.SCHEDULED,null);
                SpaceCloudJobs.ensure(app);
                String job=app.getPackageName()+" "+SpaceCloudJobs.FIRST;
                if(!started.await(3,TimeUnit.SECONDS))shell("cmd jobscheduler run -f -u current "+job);
                yes(started.await(12,TimeUnit.SECONDS),"background job did not start");
                failNow.countDown();
                yes(draining.await(8,TimeUnit.SECONDS)&&SpaceCloudJobs.running(active),"old transport never drained");
                until(()->retryEnabled(settings,false),"WAIT did not disable Retry while old socket was still closing");
                releaseDrain.countDown();
                until(()->retryEnabled(settings,true),"Retry stayed disabled after the old transport closed");
                runOnMainSync(()->{
                    View retry=visibleText(settings.getWindow().getDecorView(),"Повторить сейчас");
                    yes(retry!=null&&retry.isEnabled()&&retry.performClick(),"actual Retry button failed");
                });
                yes(retried.await(10,TimeUnit.SECONDS),"manual retry did not execute");
                until(()->SpaceCloudConfig.state(app).status==SpaceCloudConfig.Status.DONE,"retry did not finish");
            }finally{failNow.countDown();releaseDrain.countDown();runOnMainSync(settings::finish);}
        }finally{failNow.countDown();releaseDrain.countDown();SpaceCloudJobs.cancel(app);SpaceCloudConfig.forget(app);}
    }
    private boolean retryEnabled(Activity settings,boolean enabled){
        final boolean[] matched={false};
        runOnMainSync(()->{
            View retry=visibleText(settings.getWindow().getDecorView(),"Повторить сейчас");
            matched[0]=retry!=null&&retry.isEnabled()==enabled;
        });
        return matched[0];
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
        CountDownLatch detachedStarted=new CountDownLatch(1),detachedCancelled=new CountDownLatch(1),
            automaticStarted=new CountDownLatch(1),automaticCancelled=new CountDownLatch(1),
            visibleResumed=new CountDownLatch(1),visibleCancelled=new CountDownLatch(1),allowDenial=new CountDownLatch(1);
        SpaceCloudRuntime.install(new SpaceCloudRuntime.Backend(){
            @Override public SpaceCloudRuntime.Plan inspect(Context ignored,SpaceCloudRuntime.Profile p,SpaceCloudRuntime.Cancel c){
                throw new AssertionError("worker must not invoke settings inspection");
            }
            @Override public SpaceCloudRuntime.Result sync(Context ignored,SpaceCloudRuntime.Profile p,SpaceCloudRuntime.Cancel c,
                                                             boolean mayUpload,long nanos)throws IOException{
                if(c.network==null||mayUpload||nanos<=0||!"fixture-read-key".equals(p.accessKey))
                    throw new IOException("invalid route, mode, budget or credentials");
                int number=batches.incrementAndGet();
                if(number==3){
                    c.phase(SpaceCloudRuntime.WaitReason.CATALOG);
                    return new SpaceCloudRuntime.Result(SpaceCloudRuntime.Outcome.WAIT,null);
                }
                if(number>=5&&number<=7)return new SpaceCloudRuntime.Result(SpaceCloudRuntime.Outcome.CONTINUE,null);
                if(number==9||number==10||number==12){
                    if(c.refreshCatalog()!=(number==9))
                        throw new AssertionError("wrong refresh policy for detached foreground, automatic or later visible work");
                    CountDownLatch began=number==9?detachedStarted:number==10?automaticStarted:visibleResumed;
                    CountDownLatch stopped=number==9?detachedCancelled:number==10?automaticCancelled:visibleCancelled;
                    Runnable unwatch=c.watch(stopped::countDown);
                    try{
                        began.countDown();
                        awaitTransportClose(stopped,c);
                    }finally{unwatch.run();}
                }
                if(number==11){
                    if(!c.refreshCatalog())throw new AssertionError("manual sync reused a stale projection");
                    return new SpaceCloudRuntime.Result(SpaceCloudRuntime.Outcome.CONTINUE,null);
                }
                if(number==13)return new SpaceCloudRuntime.Result(SpaceCloudRuntime.Outcome.WAIT,null);
                if(number==14){
                    try{
                        if(!allowDenial.await(15,TimeUnit.SECONDS))throw new IOException("fixture denial not released");
                    }catch(InterruptedException stopped){Thread.currentThread().interrupt();c.throwIfCancelled();}
                    throw new SpaceCloudRuntime.Blocked(SpaceCloudRuntime.Blocked.Reason.ACCESS);
                }
                if(number==1){
                    // onStopJob runs on Android's main thread. A worker unwinding or the
                    // independent 90-second deadline must not count as an OS job stop.
                    CountDownLatch transportClosed=new CountDownLatch(1);
                    Runnable forget=c.watch(()->{
                        if(Looper.myLooper()==Looper.getMainLooper())cancelled.countDown();
                        transportClosed.countDown();
                    });
                    try{
                        first.countDown();
                        awaitTransportClose(transportClosed,c);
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
            yes(SpaceCloudConfig.setAutomatic(app,SpaceCloudConfig.state(app),true),"unable to initialize lifecycle fixture");
            SpaceCloudConfig.State pending=SpaceCloudConfig.state(app);
            SpaceCloudConfig.recordCheck(app,pending,new SpaceCloudRuntime.Plan(0,0,9,0,false,true));
            yes(SpaceCloudConfig.enable(app,pending,0,false,false,false),"read-only activation denied");
            SpaceCloudConfig.State live=SpaceCloudConfig.state(app);
            SpaceCloudJobs.ensure(app);
            String job=app.getPackageName()+" "+SpaceCloudJobs.FIRST;
            if(!first.await(3,TimeUnit.SECONDS))shell("cmd jobscheduler run -f -u current "+job);
            yes(first.await(35,TimeUnit.SECONDS),"OS never dispatched the first cloud batch");
            yes(SpaceCloudJobs.running(live)&&cancelled.getCount()==1,"fixture lost the job before the forced OS stop");
            // Android images print different diagnostics ("Stopping job:", "Timing out:", ...).
            // Verify the live transport was actually cancelled and the job can run again.
            shell("cmd jobscheduler timeout -u current "+job);
            yes(cancelled.await(30,TimeUnit.SECONDS),"OS onStopJob did not close the active transport");
            until(()->!SpaceCloudJobs.running(live),"cancelled batch did not release its worker");
            yes(batches.get()==1&&SpaceCloudConfig.canBatch(app,live),"unexpected state after forced OS stop");
            yes(SpaceCloudConfig.state(app).waitReason==SpaceCloudRuntime.WaitReason.SYSTEM,"OS cancellation mislabeled");
            yes(SpaceCloudConfig.state(app).failures==live.failures,
                "Android stopping a healthy job consumed a failure retry");
            phase("OS stopped the transport, released its worker and preserved the retry count");
            shell("cmd jobscheduler run -f -u current "+job);
            until(()->SpaceCloudConfig.state(app).status==SpaceCloudConfig.Status.DONE,"OS did not finish the retried batch");
            yes(batches.get()==2&&SpaceCloudConfig.state(app).transferred==8368,"unexpected worker count or result");
            JobScheduler scheduler=app.getSystemService(JobScheduler.class);
            until(()->scheduler.getPendingJob(SpaceCloudJobs.FIRST)==null,"completed initial job remained scheduled");
            yes(SpaceCloudJobs.foreground(app,()->{}),"foreground retry setup rejected");
            until(()->SpaceCloudConfig.state(app).status==SpaceCloudConfig.Status.WAIT
                &&scheduler.getPendingJob(SpaceCloudJobs.FIRST)!=null,"foreground failure lost its one-shot retry");
            yes(batches.get()==3&&SpaceCloudConfig.state(app).failures==1
                &&SpaceCloudConfig.state(app).waitReason==SpaceCloudRuntime.WaitReason.CATALOG
                &&scheduler.getPendingJob(SpaceCloudJobs.FIRST).getMinLatencyMillis()==60_000L
                &&scheduler.getPendingJob(SpaceCloudJobs.FIRST).getInitialBackoffMillis()==60_000L
                &&scheduler.getPendingJob(SpaceCloudJobs.FIRST).getBackoffPolicy()==JobInfo.BACKOFF_POLICY_EXPONENTIAL,
                "foreground failure did not preserve the 60-second retry and exponential backoff");
            shell("cmd jobscheduler run -f -u current "+job);
            until(()->SpaceCloudConfig.state(app).status==SpaceCloudConfig.Status.DONE,"retry did not complete");
            yes(batches.get()==4&&SpaceCloudConfig.state(app).failures==0
                &&SpaceCloudConfig.state(app).waitReason==SpaceCloudRuntime.WaitReason.GENERAL,
                "successful retry did not clear the failure count and category");
            phase("PASS foreground WAIT schedules dedicated one-shot retry and success clears the failure count");
            until(()->scheduler.getPendingJob(SpaceCloudJobs.FIRST)==null,"completed retry remained scheduled");
            yes(SpaceCloudJobs.foreground(app,()->{}),"foreground continuation setup rejected");
            until(()->pendingContinuation(scheduler,SpaceCloudJobs.FIRST,SpaceCloudJobs.FOLLOWUP),
                "foreground continuation is missing its bounded one-shot job");
            shell("cmd jobscheduler run -f -u current "+job);
            until(()->pendingContinuation(scheduler,SpaceCloudJobs.FOLLOWUP,SpaceCloudJobs.FIRST),
                "FIRST continuation entered failure backoff instead of FOLLOWUP");
            shell("cmd jobscheduler run -f -u current "+app.getPackageName()+" "+SpaceCloudJobs.FOLLOWUP);
            until(()->pendingContinuation(scheduler,SpaceCloudJobs.FIRST,SpaceCloudJobs.FOLLOWUP),
                "FOLLOWUP continuation did not return to a new bounded FIRST");
            shell("cmd jobscheduler run -f -u current "+job);
            until(()->SpaceCloudConfig.state(app).status==SpaceCloudConfig.Status.DONE
                &&scheduler.getPendingJob(SpaceCloudJobs.FIRST)==null,"healthy continuation chain did not finish");
            yes(batches.get()==8&&SpaceCloudConfig.state(app).failures==0,"healthy continuations used failure budget");
            phase("PASS three healthy 15-second continuations stay separate from the 60-second retry backoff");
            yes(SpaceCloudJobs.foreground(app,()->{}),"explicit detached sync button rejected while automatic");
            yes(detachedStarted.await(35,TimeUnit.SECONDS),"detached sync never reached the backend");
            yes(SpaceCloudConfig.setAutomatic(app,SpaceCloudConfig.state(app),false),"detached opt-out failed");
            yes(detachedCancelled.await(30,TimeUnit.SECONDS),"auto OFF left the explicit detached transport running");
            until(()->!SpaceCloudJobs.running(live)&&noCloudJobs(scheduler),"auto OFF left detached work or jobs behind");
            yes(batches.get()==9&&SpaceCloudConfig.state(app).failures==0&&SpaceCloudConfig.active(app,live)
                &&!SpaceCloudJobs.foreground(app,()->{}),"detached cancellation disconnected, registered a failure or allowed a new run");
            phase("PASS explicit sync while auto ON stops on opt-out without background continuation");
            yes(SpaceCloudConfig.setAutomatic(app,SpaceCloudConfig.state(app),true),"unable to re-enable for scheduler cancellation test");
            if(!automaticStarted.await(3,TimeUnit.SECONDS))shell("cmd jobscheduler run -f -u current "+job);
            yes(automaticStarted.await(35,TimeUnit.SECONDS),"automatic batch did not enter the fixture");
            yes(SpaceCloudConfig.setAutomatic(app,SpaceCloudConfig.state(app),false),"automatic opt-out failed");
            yes(automaticCancelled.await(30,TimeUnit.SECONDS),"opt-out did not close running automatic transport");
            until(()->!SpaceCloudJobs.running(live)&&noCloudJobs(scheduler),"automatic jobs survived opt-out");
            SpaceCloudConfig.State manual=SpaceCloudConfig.state(app);
            yes(SpaceCloudConfig.active(app,live)&&!manual.automatic&&!SpaceCloudJobs.automaticForeground(app,()->{})
                &&!SpaceCloudConfig.canAutomaticallyBatch(app,manual)&&SpaceCloudConfig.canContinueVisible(app,manual),
                "manual-only policy altered profile or allowed an implicit batch");
            SpaceCloudJobs.ensure(app);
            yes(noCloudJobs(scheduler),"reopening screen re-created background jobs");
            SpaceCloudJobs.VisibleSync session=SpaceCloudJobs.visibleSync(app,()->{});
            yes(session!=null&&visibleResumed.await(35,TimeUnit.SECONDS),"visible manual sync did not continue from its first slice");
            try{
                yes(noCloudJobs(scheduler)&&SpaceCloudJobs.running(live)&&session.active(),
                    "visible continuation became persistent");
            }finally{session.close();}
            yes(visibleCancelled.await(30,TimeUnit.SECONDS),"closing visible sync did not close its transport");
            until(()->!SpaceCloudJobs.running(live)&&noCloudJobs(scheduler),"visible sync survived leaving the screen");
            yes(batches.get()==12&&SpaceCloudConfig.active(app,live)&&SpaceCloudConfig.state(app).failures==0,
                "visible cancellation affected profile or consumed a failure");
            phase("PASS auto-off cancels running and persisted jobs; manual foreground continues until its screen lease closes");
            SpaceCloudJobs.VisibleSync failed=SpaceCloudJobs.visibleSync(app,()->{});
            yes(failed!=null,"manual retry test setup rejected");
            until(()->!failed.active()&&SpaceCloudConfig.state(app).status==SpaceCloudConfig.Status.WAIT,"manual failure was not displayed");
            yes(batches.get()==13&&noCloudJobs(scheduler),"manual failure queued hidden background retry");
            yes(SpaceCloudConfig.setAutomatic(app,SpaceCloudConfig.state(app),true)
                &&scheduler.getPendingJob(SpaceCloudJobs.PERIODIC)!=null,"switching back on did not restore periodic work");
            allowDenial.countDown();
            if(batches.get()==13)shell("cmd jobscheduler run -f -u current "+job);
            until(()->SpaceCloudConfig.state(app).status==SpaceCloudConfig.Status.UNAUTHORIZED&&noCloudJobs(scheduler),
                "explicit access denial was retried");
            yes(batches.get()==14&&!SpaceCloudConfig.canBatch(app,live)&&SpaceCloudConfig.state(app).failures==1,
                "denied credential stayed eligible for retries or consumed a failure");
            phase("PASS manual failure does not schedule retries; opt-in restores jobs; denial stops them");
            SpaceCloudConfig.pause(app);SpaceCloudJobs.cancel(app);
            yes(app.getSystemService(JobScheduler.class).getPendingJob(SpaceCloudJobs.PERIODIC)==null,"pause retained periodic job");
        }finally{SpaceCloudJobs.cancel(app);SpaceCloudConfig.forget(app);}
    }
    private static void awaitTransportClose(CountDownLatch closed,SpaceCloudRuntime.Cancel cancel)throws IOException{
        // Model a socket blocked in I/O. SharedPreferences publishes a new
        // epoch before commit returns and invokes automaticChanged. Polling
        // cancellation here would let the fake unregister its observer before
        // the production close hook has a chance to release the transport.
        // An interrupt alone is not evidence that the I/O close hook ran.
        long until=System.nanoTime()+TimeUnit.SECONDS.toNanos(45);
        boolean interrupted=false;
        try{
            for(;;){
                long left=until-System.nanoTime();
                if(left<=0)throw new IOException("fixture transport close timed out");
                try{
                    if(!closed.await(left,TimeUnit.NANOSECONDS))throw new IOException("fixture transport close timed out");
                    break;
                }catch(InterruptedException wake){interrupted=true;}
            }
            cancel.throwIfCancelled();
            throw new AssertionError("transport close without cancellation");
        }finally{if(interrupted)Thread.currentThread().interrupt();}
    }
    private static boolean noCloudJobs(JobScheduler scheduler){
        return scheduler.getPendingJob(SpaceCloudJobs.FIRST)==null&&scheduler.getPendingJob(SpaceCloudJobs.FOLLOWUP)==null
            &&scheduler.getPendingJob(SpaceCloudJobs.PERIODIC)==null;
    }
    private static boolean pendingContinuation(JobScheduler scheduler,int expected,int finished){
        JobInfo pending=scheduler.getPendingJob(expected);
        return pending!=null&&pending.getMinLatencyMillis()==15_000L&&scheduler.getPendingJob(finished)==null
            &&pending.isPersisted()&&pending.isRequireBatteryNotLow()&&pending.isRequireStorageNotLow();
    }
    private static void until(BooleanSupplier done,String reason)throws Exception{
        long end=System.nanoTime()+TimeUnit.SECONDS.toNanos(35);
        while(!done.getAsBoolean()&&System.nanoTime()<end)Thread.sleep(100);
        yes(done.getAsBoolean(),reason);
    }
    private void shell(String command)throws IOException{
        try(InputStream pipe=new ParcelFileDescriptor.AutoCloseInputStream(getUiAutomation().executeShellCommand(command));
                ByteArrayOutputStream out=new ByteArrayOutputStream()){
            byte[] buf=new byte[300];int n;
            while((n=pipe.read(buf))!=-1){if(out.size()+n>4096)throw new IOException("unexpected JobScheduler shell output");out.write(buf,0,n);}
            // Report only a bounded framework diagnostic; shell never sees credentials.
            phase("Android JobScheduler: "+out.toString("UTF-8").trim());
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
