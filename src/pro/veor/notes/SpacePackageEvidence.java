package pro.veor.notes;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.AtomicFile;
import java.io.*;
import java.security.*;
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
    private static final String PURPOSE="notes/android/package-owner-cohort/v3";
    private static final int CAP=40*1024;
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
        Admission(String identity,String revision,String member,Map<String,Entry> authors,boolean writeConsent){
            this.identity=identity;this.revision=revision;this.member=member;this.authors=Collections.unmodifiableMap(authors);this.writeConsent=writeConsent;
        }
    }
    private static SharedPreferences prefs(Context app,SpaceCloudRuntime.Profile p){
        return app.getSharedPreferences("notes-cloud-package-cohort-"+p.vaultId,Context.MODE_PRIVATE);
    }
    private static AtomicFile file(Context app,SpaceCloudRuntime.Profile p){
        return new AtomicFile(new File(SpaceCloudOwnership.folder(app,p.vaultId),"package-owner-evidence-v3.bin"));
    }
    static boolean armed(Context app,SpaceCloudRuntime.Profile p){return prefs(app,p).getBoolean("armed",false);}

    /** Called only by an explicit new-format authorization flow, never a
     * check/retry or old enrollment. No shipping UI invokes it yet. */
    static void install(Context app,SpaceCloudRuntime.Profile p,SpaceCloudOwnership.Trust trust,CloudAdmission.Proof existing,
                        byte[] evidence,boolean explicitOptIn,boolean explicitWriter)throws IOException{
        synchronized(SpaceCloudEngine.packageTransitionLease()){
            try(FileChannel transition=transition(app,p)){
                if(!explicitOptIn||explicitWriter&&!p.writer||!p.generation.equals(SpaceCloudConfig.state(app).generation)||
                   !SpaceCloudOwnership.current(app,trust)||armed(app,p))throw denied();
                if(p.writer){
                    Path writer=SpaceCloudOwnership.folder(app,p.vaultId).toPath().resolve("writer-"+trust.grant.member);
                    if(!Files.notExists(writer.resolve("cursor.bin"),LinkOption.NOFOLLOW_LINKS))
                        throw new IOException("Finish the previous verified archive before enabling packages");
                }
                byte[] raw=evidence==null?null:evidence.clone();
                Admission validated=parse(p,trust,existing,raw,explicitWriter);
                persist(app,p,raw);
                SpaceCloudJobs.cancel(app);
                SharedPreferences.Editor next=prefs(app,p).edit().putBoolean("armed",true).putBoolean("consent-write",explicitWriter)
                    .putString("evidence",validated.identity).putString("revision",validated.revision);
                for(Map.Entry<String,Entry> author:validated.authors.entrySet())
                    next.putLong("issued/"+author.getKey(),author.getValue().permit.issuedAt());
                if(!next.commit())throw denied();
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
                if(!next.identity.equals(state.getString("evidence","")))throw denied();
                if(next.revision.equals(state.getString("revision","")))return;
                SharedPreferences.Editor newer=state.edit().putString("revision",next.revision);
                for(Map.Entry<String,Entry> author:next.authors.entrySet()){
                    String key="issued/"+author.getKey();
                    long issued=author.getValue().permit.issuedAt();
                    if(!state.contains(key)||issued<=state.getLong(key,-1))throw denied();
                    newer.putLong(key,issued);
                }
                // Old routes see either the old credential revision or a denied
                // evidence mismatch. A power cut between file and preferences may
                // pause packages; it cannot re-admit an older signed supplement.
                SpaceCloudJobs.cancel(app);persist(app,p,raw);
                if(!newer.commit())throw denied();
            }
        }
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
    }

    static Admission read(Context app,SpaceCloudRuntime.Profile p,SpaceCloudOwnership.Trust trust,CloudAdmission.Proof existing)throws IOException{
        SharedPreferences state=prefs(app,p);
        if(!state.getBoolean("armed",false))throw denied();
        byte[] raw;
        try(InputStream in=file(app,p).openRead()){
            raw=new byte[CAP+1];int at=0;
            while(at<raw.length){int n=in.read(raw,at,raw.length-at);if(n<0)break;if(n==0)throw denied();at+=n;}
            if(at>CAP)throw denied();raw=Arrays.copyOf(raw,at);
        }catch(IOException unavailable){throw denied();}
        Admission verified=parse(p,trust,existing,raw,state.getBoolean("consent-write",false));
        if(!matches(state,verified))throw denied();
        return verified;
    }
    static boolean writerCurrent(Context app,SpaceCloudRuntime.Profile p,Admission grant){
        Entry self=grant.authors.get(grant.member);
        return grant.writeConsent&&self!=null&&self.permit.canWrite()&&self.permit.currentAt(System.currentTimeMillis())&&
            prefs(app,p).getBoolean("consent-write",false)&&current(app,p,grant);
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
        if(raw==null||raw.length<64||raw.length>CAP||existing==null||!trust.grant.providerManaged||p.hf.isEmpty())throw denied();
        long now=System.currentTimeMillis();
        try(DataInputStream outer=new DataInputStream(new ByteArrayInputStream(raw))){
            int n=outer.readUnsignedShort();if(n<8||n>128||n>=outer.available())throw denied();
            byte[] sig=new byte[n];outer.readFully(sig);
            int length=outer.readUnsignedShort();if(length<1||length>4096||length>outer.available())throw denied();
            byte[] message=new byte[length];outer.readFully(message);
            Signature check=Signature.getInstance("SHA256withECDSA");
            check.initVerify(trust.grant.owner);check.update(message);if(!check.verify(sig))throw denied();
            Map<String,CloudMixedHead.Checkpoint> authorized=new TreeMap<>();
            try(DataInputStream in=new DataInputStream(new ByteArrayInputStream(message))){
                if(!PURPOSE.equals(in.readUTF())||!p.hf.equals(in.readUTF())||!p.vaultId.equals(in.readUTF())||
                   !p.bucket.equals(in.readUTF())||!trust.grant.member.equals(in.readUTF())||
                   !trust.grant.roster.fingerprint.equals(in.readUTF())||in.readLong()!=trust.grant.roster.epoch)throw denied();
                int count=in.readUnsignedByte();
                if(count<1||count>16)throw denied();
                for(int i=0;i<count;i++){
                    String author=in.readUTF();CloudMixedHead.Checkpoint first=new CloudMixedHead.Checkpoint(in.readLong(),in.readUTF());
                    if(authorized.put(author,first)!=null)throw denied();
                }
                if(in.read()!=-1)throw denied();
            }
            // Independent provider signatures bind each supplement to the
            // exact local credential proof. They can rotate independently
            // of the immutable owner cohort and monotonic floors.
            int count=outer.readUnsignedByte();if(count!=authorized.size())throw denied();
            Map<String,Entry> authors=new TreeMap<>();
            for(int i=0;i<count;i++){
                String author=outer.readUTF();CloudMixedHead.Checkpoint first=authorized.get(author);
                int len=outer.readUnsignedShort();if(first==null||len<64||len>2048)throw denied();
                byte[] supplement=new byte[len];outer.readFully(supplement);
                CloudPackages.Permit permit=CloudPackages.verify(supplement,existing,trust.grant,author,SpaceCloudEvidence.issuer(),now);
                if(!permit.mixedAllowed()||authors.put(author,new Entry(permit,first))!=null)throw denied();
            }
            if(outer.read()!=-1||write&&(!authors.containsKey(trust.grant.member)||!authors.get(trust.grant.member).permit.canWrite()))
                throw denied();
            MessageDigest fingerprint=MessageDigest.getInstance("SHA-256");
            return new Admission(SpaceCode.hex(fingerprint.digest(message)),SpaceCode.hex(fingerprint.digest(raw)),trust.grant.member,authors,write);
        }catch(GeneralSecurityException|IOException unknown){throw denied();}
    }
    private static IOException denied(){return new SpaceCloudRuntime.Blocked(SpaceCloudRuntime.Blocked.Reason.PACKAGES);}
}
