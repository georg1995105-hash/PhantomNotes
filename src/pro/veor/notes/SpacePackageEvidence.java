package pro.veor.notes;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.AtomicFile;
import java.io.*;
import java.nio.channels.FileChannel;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.*;
import java.util.*;
import java.util.function.BooleanSupplier;
import pro.veor.notes.cloudlab.*;

/** Explicit owner authorization for future package heads, separate from the
 * provider's package permission and local write consent. A legacy profile
 * never has this marker. Once armed, missing or invalid evidence fails closed. */
final class SpacePackageEvidence {
    private static final int CAP=CloudPackageCohort.CAP;
    private SpacePackageEvidence(){}
    static final class Entry {
        final CloudPackages.Permit permit;
        final CloudMixedHead.Checkpoint initial;
        Entry(CloudPackages.Permit permit,CloudMixedHead.Checkpoint initial){this.permit=permit;this.initial=initial;}
    }
    static final class Admission {
        final String identity,revision,member;
        final Map<String,Entry> authors;
        final boolean writeConsent;
        final CloudPackageCohort.Verified verified;
        Admission(CloudPackageCohort.Verified verified,String member,Map<String,Entry> authors,boolean writeConsent){
            this.verified=verified;this.identity=verified.owner.identity;this.revision=verified.revision;this.member=member;
            this.authors=Collections.unmodifiableMap(authors);this.writeConsent=writeConsent;
        }
    }
    private static SharedPreferences prefs(Context app,SpaceCloudRuntime.Profile p){
        return app.getSharedPreferences("notes-cloud-package-cohort-"+p.vaultId,Context.MODE_PRIVATE);
    }
    private static AtomicFile file(Context app,SpaceCloudRuntime.Profile p){
        return new AtomicFile(new File(SpaceCloudOwnership.folder(app,p.vaultId),"package-owner-evidence-v3.bin"));
    }
    static boolean armed(Context app,SpaceCloudRuntime.Profile p){return prefs(app,p).getBoolean("armed",false);}

    static final class Preview {
        final boolean renewal,writer;
        private final String revision;
        private Preview(boolean renewal,boolean writer,String revision){this.renewal=renewal;this.writer=writer;this.revision=revision;}
    }

    /** Settings owns the content URI only for the user-picker result.
     * Neither a preview nor possession of a file enables the writer. */
    static Preview preview(Context app,SpaceCloudConfig.State expected,byte[] raw)throws IOException{
        try(SpaceCloudRuntime.Profile p=SpaceCloudConfig.open(app,expected,false)){
            SpaceCloudOwnership.Trust trust=SpaceCloudOwnership.read(app,p);
            CloudAdmission.Proof verified=SpaceCloudEvidence.read(app,p,trust);
            boolean renewal=armed(app,p);
            boolean writer=renewal?prefs(app,p).getBoolean("consent-write",false):p.writer;
            Admission candidate=parse(p,trust,verified,raw,writer);
            if(renewal)checkReplacement(prefs(app,p),candidate);
            else {initialGate(app,p,trust,writer);checkWriterOriginals(app,writer);}
            return new Preview(renewal,writer,candidate.revision);
        }
    }

    static void importFromSettings(Context app,SpaceCloudConfig.State expected,byte[] raw,Preview preview)throws IOException{
        if(preview==null)throw denied();
        synchronized(SpaceCloudEngine.packageTransitionLease()){
            try(SpaceCloudRuntime.Profile p=SpaceCloudConfig.open(app,expected,false)){
                SpaceCloudOwnership.Trust trust=SpaceCloudOwnership.read(app,p);
                CloudAdmission.Proof verified=SpaceCloudEvidence.read(app,p,trust);
                Admission candidate=parse(p,trust,verified,raw,preview.writer);
                if(!SpaceCloudConfig.same(app,expected)||!candidate.revision.equals(preview.revision)||
                   preview.renewal!=armed(app,p)||Thread.currentThread().isInterrupted())throw denied();
                if(preview.renewal){
                    if(preview.writer!=prefs(app,p).getBoolean("consent-write",false))throw denied();
                    renew(app,p,trust,verified,raw);
                    SpaceCloudConfig.packageEvidenceRenewed(app,expected);
                }else{
                    checkWriterOriginals(app,preview.writer);install(app,p,trust,verified,raw,true,preview.writer);
                }
            }
        }
    }

    private static void checkWriterOriginals(Context app,boolean writer)throws IOException{
        if(writer&&(!SpaceCloudBootstrap.writerAllowed(app)||!SpaceAuto.allowed(app)||!SpaceHub.get(app).cloudOnly()||
            !SpaceHub.get(app).automatic()))throw denied();
    }
    private static void initialGate(Context app,SpaceCloudRuntime.Profile p,SpaceCloudOwnership.Trust trust,boolean consent)throws IOException{
        if(consent!=p.writer)throw denied();
        if(p.writer){
            Path writer=SpaceCloudOwnership.folder(app,p.vaultId).toPath().resolve("writer-"+trust.grant.member);
            if(!Files.notExists(writer.resolve("cursor.bin"),LinkOption.NOFOLLOW_LINKS))throw new LegacyPending();
        }
        // Initial import cannot silently change an already running mode.
        // Leave the subsequent manual Resume action unchanged.
        if(SpaceCloudConfig.state(app).enabled)throw new PauseFirst();
    }
    private static void checkReplacement(SharedPreferences state,Admission next)throws IOException{
        if(!next.identity.equals(state.getString("evidence","")))throw denied();
        if(next.revision.equals(state.getString("revision","")))return;
        for(Map.Entry<String,Entry> author:next.authors.entrySet()){
            String key="issued/"+author.getKey();
            if(!state.contains(key)||author.getValue().permit.issuedAt()<=state.getLong(key,-1))throw denied();
        }
    }

    /** Called only by an explicit new-format authorization flow, never a
     * check/retry or old enrollment. */
    static void install(Context app,SpaceCloudRuntime.Profile p,SpaceCloudOwnership.Trust trust,CloudAdmission.Proof existing,
                        byte[] evidence,boolean explicitOptIn,boolean explicitWriter)throws IOException{
        synchronized(SpaceCloudEngine.packageTransitionLease()){
            try(FileChannel transition=transition(app,p)){
                if(!explicitOptIn||explicitWriter&&!p.writer||!p.generation.equals(SpaceCloudConfig.state(app).generation)||
                   !SpaceCloudOwnership.current(app,trust)||armed(app,p))throw denied();
                initialGate(app,p,trust,explicitWriter);
                byte[] raw=evidence==null?null:evidence.clone();
                Admission validated=parse(p,trust,existing,raw,explicitWriter);
                // Ownership was already verified before this lock. Serialize
                // only the final generation CAS, file/readback and prefs.
                synchronized(SpaceCloudConfig.class){
                    SpaceCloudConfig.State expected=SpaceCloudConfig.state(app);
                    if(Thread.currentThread().isInterrupted()||!p.generation.equals(expected.generation)||armed(app,p))throw denied();
                    if(expected.enabled)throw new PauseFirst();
                    persist(app,p,raw);
                    SharedPreferences.Editor next=prefs(app,p).edit().putBoolean("armed",true).putBoolean("consent-write",explicitWriter)
                        .putString("evidence",validated.identity).putString("revision",validated.revision);
                    for(Map.Entry<String,Entry> author:validated.authors.entrySet())
                        next.putLong("issued/"+author.getKey(),author.getValue().permit.issuedAt());
                    if(!next.commit())throw denied();
                }
                SpaceCloudJobs.cancel(app);
            }
        }
    }

    /** Replace provider supplements only. The original owner-signed cohort
     * and all local monotonic floors are unchanged; no new pairing or local
     * write consent is created here. Credential renewal is a separate workflow. */
    static void renew(Context app,SpaceCloudRuntime.Profile p,SpaceCloudOwnership.Trust trust,CloudAdmission.Proof existing,
                      byte[] evidence)throws IOException{
        synchronized(SpaceCloudEngine.packageTransitionLease()){
            try(FileChannel transition=transition(app,p)){
                SharedPreferences state=prefs(app,p);
                if(!state.getBoolean("armed",false)||!p.generation.equals(SpaceCloudConfig.state(app).generation)||
                   !SpaceCloudOwnership.current(app,trust))throw denied();
                byte[] raw=evidence==null?null:evidence.clone();
                Admission next=parse(p,trust,existing,raw,state.getBoolean("consent-write",false));
                synchronized(SpaceCloudConfig.class){
                    if(Thread.currentThread().isInterrupted()||!p.generation.equals(SpaceCloudConfig.state(app).generation)||
                       !state.getBoolean("armed",false))throw denied();
                    checkReplacement(state,next);
                    if(next.revision.equals(state.getString("revision",""))){
                        // Restore only the exact existing approved file.
                        try{if(Arrays.equals(raw,readInstalled(app,p)))return;}catch(IOException missing){}
                        persist(app,p,raw);
                    }else{
                        replace(app,p,state,next,raw);
                    }
                }
                SpaceCloudJobs.cancel(app);
            }
        }
    }
    /** The existing automatic job may extend its already-active grant; it
     * cannot arm, change quota/consent, cancel the job, or resume a pause. */
    static Admission renewAutomatically(Context app,SpaceCloudRuntime.Profile p,SpaceCloudOwnership.Trust trust,
                                        CloudAdmission.Proof existing,Admission before,CloudPackageRenewal.Update update,
                                        BooleanSupplier run)throws IOException{
        synchronized(SpaceCloudEngine.packageTransitionLease()){
            try(FileChannel transition=transition(app,p)){
                if(!run.getAsBoolean()||!SpaceCloudOwnership.current(app,trust)||!current(app,p,before))throw denied();
                byte[] raw=update.snapshot();
                Admission next=parse(p,trust,existing,raw,before.writeConsent);
                SharedPreferences state=prefs(app,p);
                synchronized(SpaceCloudConfig.class){
                    if(Thread.currentThread().isInterrupted()||!run.getAsBoolean()||!state.getBoolean("armed",false)||
                       !matches(state,before)||before.writeConsent!=state.getBoolean("consent-write",false)||
                       !update.revision().equals(next.revision)||!update.replaces(before.verified,System.currentTimeMillis()))throw denied();
                    checkReplacement(state,next);
                    replace(app,p,state,next,raw);
                }
                return next;
            }
        }
    }

    private static void replace(Context app,SpaceCloudRuntime.Profile p,SharedPreferences state,Admission next,byte[] raw)throws IOException{
        SharedPreferences.Editor newer=state.edit().putString("revision",next.revision);
        for(Map.Entry<String,Entry> author:next.authors.entrySet())
            newer.putLong("issued/"+author.getKey(),author.getValue().permit.issuedAt());
        // A power cut between records pauses reads; never re-admit an older supplement.
        persist(app,p,raw);
        if(!newer.commit())throw denied();
    }

    private static FileChannel transition(Context app,SpaceCloudRuntime.Profile p)throws IOException{
        Path lock=SpaceCloudOwnership.folder(app,p.vaultId).toPath().resolve("package-transition.lock");
        FileChannel opened=FileChannel.open(lock,StandardOpenOption.CREATE,StandardOpenOption.WRITE,LinkOption.NOFOLLOW_LINKS);
        boolean owned=false;
        try{
            try{owned=opened.tryLock()!=null;}
            catch(OverlappingFileLockException busy){throw denied();}
            if(!owned)throw denied();
            return opened;
        }finally{if(!owned)opened.close();}
    }
    private static void persist(Context app,SpaceCloudRuntime.Profile p,byte[] raw)throws IOException{
        AtomicFile file=file(app,p);FileOutputStream stream=null;
        try{
            stream=file.startWrite();stream.write(raw);file.finishWrite(stream);stream=null;
        }finally{if(stream!=null)file.failWrite(stream);}
        if(!Arrays.equals(raw,readInstalled(app,p)))throw denied();
    }

    static Admission read(Context app,SpaceCloudRuntime.Profile p,SpaceCloudOwnership.Trust trust,CloudAdmission.Proof existing)throws IOException{
        SharedPreferences state=prefs(app,p);
        if(!state.getBoolean("armed",false))throw denied();
        Admission verified=parse(p,trust,existing,readInstalled(app,p),state.getBoolean("consent-write",false));
        if(!matches(state,verified))throw denied();
        return verified;
    }
    static boolean writerCurrent(Context app,SpaceCloudRuntime.Profile p,Admission grant){
        Entry self=grant.authors.get(grant.member);
        return grant.writeConsent&&self!=null&&self.permit.canWrite()&&self.permit.currentAt(System.currentTimeMillis())&&
            prefs(app,p).getBoolean("consent-write",false)&&current(app,p,grant);
    }
    private static byte[] readInstalled(Context app,SpaceCloudRuntime.Profile p)throws IOException{
        try(InputStream in=file(app,p).openRead()){
            byte[] raw=new byte[CAP+1];int at=0;
            while(at<raw.length){int n=in.read(raw,at,raw.length-at);if(n<0)break;if(n==0)throw denied();at+=n;}
            if(at>CAP)throw denied();return Arrays.copyOf(raw,at);
        }catch(IOException unavailable){throw denied();}
    }
    static boolean current(Context app,SpaceCloudRuntime.Profile p,Admission grant){return current(app,p.vaultId,grant);}
    static boolean current(Context app,String vault,Admission grant){
        SharedPreferences now=app.getSharedPreferences("notes-cloud-package-cohort-"+vault,Context.MODE_PRIVATE);
        return now.getBoolean("armed",false)&&matches(now,grant);
    }
    private static boolean matches(SharedPreferences state,Admission grant){
        return grant.identity.equals(state.getString("evidence",""))&&grant.revision.equals(state.getString("revision",""));
    }

    // One existing Android worker/INDEX_LEASE owns projected floors, not the
    // file preview threads. Never guess a checkpoint from an unsigned LIST.
    static CloudMixedHead.Checkpoint floor(Context app,SpaceCloudRuntime.Profile p,Admission grant,String author)throws IOException{
        Entry entry=grant.authors.get(author);
        if(entry==null||!current(app,p,grant))throw denied();
        SharedPreferences local=prefs(app,p);String key="floor/"+author;
        if(!local.contains(key)){
            if(local.getBoolean("has-floor/"+author,false))throw denied();
            return entry.initial;
        }
        String[] parts=local.getString(key,"").split("/",-1);
        try{
            if(parts.length!=3||!parts[0].equals(grant.identity))throw denied();
            CloudMixedHead.Checkpoint floor=new CloudMixedHead.Checkpoint(Long.parseLong(parts[1]),parts[2]);
            if(floor.sequence<entry.initial.sequence||
               floor.sequence==entry.initial.sequence&&!floor.digest.equals(entry.initial.digest))throw denied();
            return floor;
        }catch(IllegalArgumentException damage){throw denied();}
    }
    static void acknowledge(Context app,SpaceCloudRuntime.Profile p,Admission grant,Map<String,CloudMixedHead.Checkpoint> heads,
                            BooleanSupplier live)throws IOException{
        if(!current(app,p,grant)||!live.getAsBoolean())throw denied();
        SharedPreferences.Editor atomic=prefs(app,p).edit();
        for(Map.Entry<String,CloudMixedHead.Checkpoint> row:heads.entrySet()){
            CloudMixedHead.Checkpoint previous=floor(app,p,grant,row.getKey()),next=row.getValue();
            if(next.sequence<previous.sequence||next.sequence==previous.sequence&&!next.digest.equals(previous.digest))throw denied();
            atomic.putBoolean("has-floor/"+row.getKey(),true)
                .putString("floor/"+row.getKey(),grant.identity+"/"+next.sequence+"/"+next.digest);
        }
        if(!live.getAsBoolean()||!atomic.commit()||!live.getAsBoolean())throw denied();
    }

    private static Admission parse(SpaceCloudRuntime.Profile p,SpaceCloudOwnership.Trust trust,CloudAdmission.Proof existing,
                                   byte[] raw,boolean write)throws IOException{
        if(existing==null||!trust.grant.providerManaged||p.hf.isEmpty())throw denied();
        try{
            CloudPackageCohort.Verified file=CloudPackageCohort.verify(raw,p.hf,trust.grant,existing,
                SpaceCloudEvidence.issuer(),System.currentTimeMillis());
            Map<String,Entry> authors=new TreeMap<>();
            for(Map.Entry<String,CloudPackages.Permit> row:file.permits.entrySet())
                authors.put(row.getKey(),new Entry(row.getValue(),file.owner.authors.get(row.getKey())));
            if(write&&(!authors.containsKey(trust.grant.member)||!authors.get(trust.grant.member).permit.canWrite()))throw denied();
            return new Admission(file,trust.grant.member,authors,write);
        }catch(IOException invalid){throw denied();}
    }
    static final class PauseFirst extends IOException {
        PauseFirst(){super("Pause current cloud mode before enabling packages");}
    }
    static final class LegacyPending extends IOException {
        LegacyPending(){super("Previous archive still synchronizing");}
    }
    private static IOException denied(){return new SpaceCloudRuntime.Blocked(SpaceCloudRuntime.Blocked.Reason.PACKAGES);}
}
