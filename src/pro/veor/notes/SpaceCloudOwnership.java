package pro.veor.notes;

import android.app.*;
import android.content.Context;
import android.content.SharedPreferences;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.text.InputFilter;
import android.view.View;
import android.widget.*;
import java.io.*;
import java.security.*;
import java.security.spec.ECGenParameterSpec;
import java.util.*;
import java.util.concurrent.*;
import pro.veor.notes.cloudlab.*;

/** Local custody of device and distinct owner signers. Owner trust does not
 * come from the LAN code, S3 response, clipboard suggestion or recovery key. */
final class SpaceCloudOwnership {
    private static final String STORE="AndroidKeyStore", META="notes-cloud-ownership-v1";
    private static final ThreadPoolExecutor IO=new ThreadPoolExecutor(0,1,6,TimeUnit.SECONDS,
        new ArrayBlockingQueue<>(4),r->new Thread(r,"NotesCloudOwner"));
    private static final String DEVICE_ALIAS="Notes.Cloud.Device.Public.v1";
    private static final String OWNER_ALIAS="Notes.Cloud.Owner.Public.v1";
    private static final Base64.Encoder ENCODE=Base64.getUrlEncoder().withoutPadding();
    private static final Base64.Decoder DECODE=Base64.getUrlDecoder();
    private SpaceCloudOwnership(){}
    static final class Trust {
        final CloudGrant.Verified grant;
        final KeyPair device;
        final String generation;
        final int group;
        Trust(CloudGrant.Verified grant,KeyPair device,String generation,int group){
            this.grant=grant;this.device=device;this.generation=generation;this.group=group;
        }
    }
    private static SharedPreferences prefs(Context c){return c.getSharedPreferences(META,Context.MODE_PRIVATE);}
    private static synchronized KeyPair keys(String alias,boolean generate)throws IOException{
        try{
            KeyStore store=KeyStore.getInstance(STORE);store.load(null);
            KeyStore.Entry previous=store.getEntry(alias,null);
            if(previous instanceof KeyStore.PrivateKeyEntry){
                KeyStore.PrivateKeyEntry key=(KeyStore.PrivateKeyEntry)previous;
                return new KeyPair(key.getCertificate().getPublicKey(),key.getPrivateKey());
            }
            if(!generate)throw new IOException("Device signer unavailable");
            KeyPairGenerator gen=KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC,STORE);
            gen.initialize(new KeyGenParameterSpec.Builder(alias,KeyProperties.PURPOSE_SIGN|KeyProperties.PURPOSE_VERIFY)
                .setAlgorithmParameterSpec(new ECGenParameterSpec("secp256r1")).setDigests(KeyProperties.DIGEST_SHA256).build());
            return gen.generateKeyPair();
        }catch(GeneralSecurityException|RuntimeException invalid){throw new IOException("Cloud signing key unavailable",invalid);}
    }
    static File folder(Context app,String vault){
        if(!vault.matches("[0-9a-f]{32}"))throw new IllegalArgumentException("Invalid vault");
        return new File(app.getNoBackupFilesDir(),"notes-cloud-vault-"+vault);
    }
    private static CloudOutbox records(Context app,SpaceCloudRuntime.Profile p,String self)throws IOException {
        return new CloudOutbox(new File(folder(app,p.vaultId),"trust").toPath(),p.vaultId,self,p.recovery);
    }
    private static String value(String v,String field){return v+"-"+field;}
    private static String localGroup(SpaceHub hub){return SpaceCode.hex(SpaceCode.digest(hub.code()));}
    static synchronized Trust read(Context c,SpaceCloudRuntime.Profile p)throws IOException{
        SpaceHub hub=SpaceHub.get(c);String self=hub.self();SharedPreferences pref=prefs(c);
        long floor=pref.getLong(value(p.vaultId,"epoch"),0);
        String fp=pref.getString(value(p.vaultId,"owner"),"");
        String receipt=pref.getString(value(p.vaultId,"roster"),"");
        String gen=pref.getString(value(p.vaultId,"generation"),"");
        if(floor<=0||fp.isEmpty()||receipt.isEmpty()||gen.isEmpty()||!hub.enabled()||
           !pref.getString(value(p.vaultId,"group"),"").equals(localGroup(hub)))throw denied();
        byte[] archived=records(c,p,self).load("pending");
        if(archived==null)throw denied();
        KeyPair our=keys(DEVICE_ALIAS,false);
        try{
            CloudGrant.Verified checked=CloudGrant.restore(archived,p.vaultId,p.bucket,self,our.getPublic(),fp,floor,System.currentTimeMillis());
            if(!receipt.equals(checked.roster.fingerprint)||floor!=checked.roster.epoch||
                p.writer!=(checked.roster.members.get(self).reservedBytes>0))throw denied();
            return new Trust(checked,our,gen,hub.session());
        }catch(IOException invalid){throw denied();}
        finally{Arrays.fill(archived,(byte)0);}
    }
    static byte[] existingPackageRequest(Context app,SpaceCloudConfig.State expected)throws IOException {
        // Config.open acquires the configuration monitor. Do this before
        // ownership; enableEnrolled already acquires these in that order.
        try(SpaceCloudRuntime.Profile profile=SpaceCloudConfig.open(app,expected,false)){
            synchronized(SpaceCloudOwnership.class){
                Trust trust=read(app,profile);
                if(!trust.grant.providerManaged||!current(app,trust)||!SpaceCloudConfig.same(app,expected))throw denied();
                byte[] exactInvite=records(app,profile,trust.grant.member).load("pending");
                SpaceCloudEvidence.Receipt exactProof=SpaceCloudEvidence.receipt(app,profile,trust);
                byte[] signed=CloudPackageRecovery.create(profile.hf,trust.grant,SpaceCloudEvidence.issuer(),trust.device,
                    exactInvite,exactProof.bytes,exactProof.proof.identity,System.currentTimeMillis());
                if(!current(app,trust)||!SpaceCloudConfig.same(app,expected))throw denied();
                return signed;
            }
        }
    }
    static synchronized boolean ledgerInitPermitted(String vault,String author)throws IOException {
        return !knownLedger(vault,author);
    }
    static synchronized void rememberLedger(String vault,String author)throws IOException {
        keys(ledgerAlias(vault,author),true);
    }
    private static boolean knownLedger(String vault,String author)throws IOException {
        try{
            KeyStore store=KeyStore.getInstance(STORE);store.load(null);
            return store.containsAlias(ledgerAlias(vault,author));
        }catch(GeneralSecurityException failed){throw new IOException("Budget custody unavailable",failed);}
    }
    private static String ledgerAlias(String vault,String author){
        if(!vault.matches("[0-9a-f]{32}")||!author.matches("[0-9a-f]{32}"))throw new IllegalArgumentException("Invalid author namespace");
        return "Notes.Cloud.Budget.v1."+vault+"."+author;
    }
    static boolean current(Context app,Trust t){
        String vault=t.grant.roster.vault;
        return SpaceHub.get(app).session()==t.group&&System.currentTimeMillis()<t.grant.expiresAt&&
            prefs(app).getString(value(vault,"generation"),"").equals(t.generation);
    }
    private static SpaceCloudRuntime.Blocked denied(){return new SpaceCloudRuntime.Blocked(SpaceCloudRuntime.Blocked.Reason.TRUST);}
    static KeyPair deviceKey(boolean generate)throws IOException{return keys(DEVICE_ALIAS,generate);}
    static synchronized void accept(Context app,SpaceCloudRuntime.Profile p,byte[] invite,String enteredOwner)throws IOException{
        SpaceHub hub=SpaceHub.get(app);String self=hub.self();KeyPair ours=keys(DEVICE_ALIAS,true);
        SharedPreferences pref=prefs(app);
        String pinned=pref.getString(value(p.vaultId,"owner"),"");
        long old=pref.getLong(value(p.vaultId,"epoch"),1);
        String trust=pinned.isEmpty()?enteredOwner:pinned;
        if(!enteredOwner.isEmpty()&&!trust.equals(enteredOwner))throw denied();
        if(!hub.enabled())throw denied();
        String group=localGroup(hub);
        CloudGrant.Verified checked=CloudGrant.verify(invite,p.vaultId,p.bucket,self,ours.getPublic(),trust,old,System.currentTimeMillis());
        if(p.writer!=(checked.roster.members.get(self).reservedBytes>0))throw denied();
        String previous=pref.getString(value(p.vaultId,"roster"),"");
        if(!previous.isEmpty()&&old==checked.roster.epoch&&!previous.equals(checked.roster.fingerprint))throw denied();
        // Cancel before changing ownership. If killed between these atomic writes,
        // new and old trust do not match => fail closed until explicit import.
        SpaceCloudJobs.cancel(app);
        records(app,p,self).save("pending",invite);
        if(!pref.edit().putString(value(p.vaultId,"owner"),trust)
            .putLong(value(p.vaultId,"epoch"),checked.roster.epoch)
            .putString(value(p.vaultId,"group"),group)
            .putString(value(p.vaultId,"roster"),checked.roster.fingerprint)
            .putString(value(p.vaultId,"generation"),SpaceCode.id()).commit())throw denied();
        hub.cloud.clear(null);hub.signal();
    }
    private static String encodePasswordless(byte[] raw){return ENCODE.encodeToString(raw);}
    private static byte[] parse(String raw)throws IOException{
        try{if(raw.length()>60_000)throw new IOException("Invitation too large");return DECODE.decode(raw.trim());}
        catch(IllegalArgumentException fail){throw new IOException("Invalid invitation",fail);}
    }
    private static String passport(String id,PublicKey key){return "notes-device-v1:"+id+":"+encodePasswordless(key.getEncoded());}
    private static CloudRoster.Member device(String code,String name,long total)throws IOException{
        String[] parts=code.split(":",-1);
        if(parts.length!=3||!parts[0].equals("notes-device-v1")||!parts[1].matches("[0-9a-f]{32}"))
            throw new IOException("Invalid device ID");
        return new CloudRoster.Member(parts[1],name,CloudGrant.publicKey(parse(parts[2])),total);
    }
    static void show(SpaceCloudSettings screen){
        if((screen.getResources().getConfiguration().uiMode&android.content.res.Configuration.UI_MODE_TYPE_MASK)
                ==android.content.res.Configuration.UI_MODE_TYPE_TELEVISION){
            message(screen,"На телевизоре пока доступен только прежний локальный обмен.");
            return;
        }
        new AlertDialog.Builder(screen).setTitle("Доверенные устройства")
            .setItems(new String[]{"Паспорт этого устройства","Принять приглашение","Выдать приглашение владельца","Восстановление владельца"},
                     (d,i)->{if(i==0)passport(screen);else if(i==1)enter(screen);else if(i==2)issue(screen);
                         else screen.startActivity(new android.content.Intent(screen,SpaceCloudOwnerRecoveryActivity.class));}).show();
    }
    private static void passport(SpaceCloudSettings screen){
        async(screen,()->output(screen,"Паспорт устройства",passport(SpaceHub.get(screen).self(),keys(DEVICE_ALIAS,true).getPublic())));
    }
    private static EditText entry(SpaceCloudSettings a,String hint,int max){
        EditText text=new EditText(a);text.setHint(hint);text.setFilters(new InputFilter[]{new InputFilter.LengthFilter(max)});return text;
    }
    private static LinearLayout form(SpaceCloudSettings screen){
        LinearLayout form=new LinearLayout(screen);form.setOrientation(LinearLayout.VERTICAL);
        int edge=(int)(16*screen.getResources().getDisplayMetrics().density);form.setPadding(edge,edge,edge,edge);
        return form;
    }
    private static void enter(SpaceCloudSettings screen){
        LinearLayout form=form(screen);EditText fp=entry(screen,"Отпечаток владельца (64 знака)",64),
            packet=entry(screen,"Приглашение для этого устройства",60_000);
        form.addView(fp);form.addView(packet);
        new AlertDialog.Builder(screen).setTitle("Принять приглашение")
            .setMessage("При первой привязке сверьте отпечаток с владельцем по доверенному каналу. Приглашение не содержит ключей Bucket.ru.")
            .setView(form).setNegativeButton("Отмена",null).setPositiveButton("Принять",(d,w)->{
                String pin=fp.getText().toString().trim().toLowerCase(Locale.ROOT),ticket=packet.getText().toString();
                async(screen,()->{
                    try(SpaceCloudRuntime.Profile profile=SpaceCloudConfig.open(screen,SpaceCloudConfig.state(screen),false)){
                        accept(screen,profile,parse(ticket),pin);
                    }
                    message(screen,"Устройство подтверждено. Теперь можно проверить подключение.");
                });
            }).show();
    }
    private static void issue(SpaceCloudSettings screen){
        LinearLayout in=form(screen);
        EditText node=entry(screen,"Паспорт устройства или пусто для этого",512),
            name=entry(screen,"Имя устройства",128),room=entry(screen,"Лимит устройства, ГиБ (0 = просмотр)",12),
            limit=entry(screen,"Общий лимит, ГиБ (только для нового архива)",12);
        room.setInputType(2);limit.setInputType(2);
        for(EditText t:new EditText[]{node,name,room,limit})in.addView(t);
        new AlertDialog.Builder(screen).setTitle("Приглашение от владельца")
            .setMessage("Выдавайте только своему устройству. Для нового архива сначала сохраните комплект восстановления владельца. Отпечаток и ключи доступа передавайте отдельно.")
            .setView(in).setNegativeButton("Отмена",null).setPositiveButton("Подготовить",(d,w)->{
                String member=node.getText().toString().trim(),label=name.getText().toString().trim();
                String allowance=room.getText().toString().trim(),max=limit.getText().toString().trim();
                async(screen,()->make(screen,member,label,allowance,max));
            }).show();
    }
    private static synchronized void make(SpaceCloudSettings screen,String member,String label,String allowance,String cap)throws Exception{
        try(SpaceCloudRuntime.Profile p=SpaceCloudConfig.open(screen,SpaceCloudConfig.state(screen),false)){
            final String self=SpaceHub.get(screen).self();KeyPair our=keys(DEVICE_ALIAS,true);
            KeyPair owner=ownerSigner(screen,p);
            if(member.isEmpty())member=passport(self,our.getPublic());
            long share=allowance.isEmpty()?0:Math.multiplyExact(Long.parseLong(allowance),SpaceCloudConfig.GIB);
            CloudRoster.Member arriving=device(member,label.isEmpty()?"Устройство":label,share);
            // Validate our own role before recording a new signed immutable allocation.
            if(arriving.device.equals(self)&&p.writer!=(arriving.reservedBytes>0))throw denied();
            CloudOutbox saved=records(screen,p,self);
            byte[] previous=saved.load("cursor");
            long epoch=1,limit=cap.isEmpty()?0:Math.multiplyExact(Long.parseLong(cap),SpaceCloudConfig.GIB);
            Map<String,CloudRoster.Member> roster=new TreeMap<>();
            if(previous!=null){
                CloudRoster.Verified old=ownerRoster(screen,p,owner,previous);
                roster.putAll(old.members);limit=old.limit;epoch=old.epoch;
            }else if(SpaceCloudOwnerCustody.find(p.vaultId)==null||prefs(screen).getLong(value(p.vaultId,"portable-floor"),0)>0||
                    !prefs(screen).getString(value(p.vaultId,"owner"),"").isEmpty())throw denied();
            CloudRoster.Member old=roster.get(arriving.device);
            if(old!=null&&(!MessageDigest.isEqual(old.signingKey.getEncoded(),arriving.signingKey.getEncoded())
                 ||old.reservedBytes!=arriving.reservedBytes))throw denied(); // no accidental budget reassignment
            byte[] signed=previous;
            if(old==null){
                roster.put(arriving.device,arriving);
                if(previous!=null)epoch=Math.addExact(epoch,1);
                signed=CloudRoster.sign(p.vaultId,epoch,limit,new ArrayList<>(roster.values()),owner.getPrivate());
                saved.save("cursor",signed);
                if(SpaceCloudOwnerCustody.find(p.vaultId)!=null)rememberPortable(screen,p,CloudGrant.fingerprint(owner.getPublic()),
                    CloudRoster.verify(p.vaultId,epoch,owner.getPublic(),signed));
            }
            long now=System.currentTimeMillis();
            Map<String,CloudIndex.Checkpoint> observed=Collections.emptyMap();
            File heads=new File(folder(screen,p.vaultId),"heads-v1.bin");
            if(heads.isFile()){
                CloudRoster.Verified trust=CloudRoster.verify(p.vaultId,1,owner.getPublic(),signed);
                observed=CloudMilestones.witnessesFor(heads.toPath(),trust);
            }
            byte[] ticket=CloudGrant.make(p.vaultId,p.bucket,arriving.device,now+CloudGrant.DEFAULT_TTL_MS,now,owner,signed,observed);
            if(arriving.device.equals(self))accept(screen,p,ticket,CloudGrant.fingerprint(owner.getPublic()));
            output(screen,old==null?"Приглашение готово · сохраните новый список":"Отпечаток владельца и приглашение",
                CloudGrant.fingerprint(owner.getPublic())+"\n\n"+encodePasswordless(ticket));
        }
    }
    private static KeyPair ownerSigner(Context app,SpaceCloudRuntime.Profile p)throws IOException{
        KeyPair portable=SpaceCloudOwnerCustody.find(p.vaultId);
        String saved=prefs(app).getString(value(p.vaultId,"portable-owner"),"");
        if(portable==null&&saved.isEmpty())return keys(OWNER_ALIAS,false); // pre-existing legacy signer only
        if(portable==null||!saved.equals(CloudGrant.fingerprint(portable.getPublic())))throw denied();
        return portable;
    }
    private static CloudRoster.Verified ownerRoster(Context app,SpaceCloudRuntime.Profile p,KeyPair signer,byte[] raw)throws IOException{
        SharedPreferences state=prefs(app);long floor=state.getLong(value(p.vaultId,"portable-floor"),0);
        CloudRoster.Verified roster=CloudRoster.verify(p.vaultId,Math.max(1,floor),signer.getPublic(),raw);
        if(floor>0&&roster.epoch==floor&&!roster.fingerprint.equals(state.getString(value(p.vaultId,"portable-roster"),"")))throw denied();
        return roster;
    }
    private static void rememberPortable(Context app,SpaceCloudRuntime.Profile p,String pin,CloudRoster.Verified roster)throws IOException{
        SharedPreferences.Editor change=prefs(app).edit().putString(value(p.vaultId,"portable-owner"),pin);
        if(roster!=null)change.putLong(value(p.vaultId,"portable-floor"),roster.epoch)
            .putString(value(p.vaultId,"portable-roster"),roster.fingerprint);
        if(!change.commit())throw denied();
    }
    private static byte[] ownCursor(Context app,SpaceCloudRuntime.Profile profile)throws IOException{
        return records(app,profile,SpaceHub.get(app).self()).load("cursor");
    }
    static synchronized boolean portableProvisionAllowed(Context app,SpaceCloudRuntime.Profile profile)throws IOException{
        // Legacy custody was not portable. Never quietly displace it in any local vault.
        return !SpaceCloudOwnerCustody.exists(OWNER_ALIAS)&&!SpaceCloudOwnerCustody.exists(SpaceCloudOwnerCustody.alias(profile.vaultId))
            &&ownCursor(app,profile)==null&&prefs(app).getString(value(profile.vaultId,"owner"),"").isEmpty()
            &&prefs(app).getString(value(profile.vaultId,"portable-owner"),"").isEmpty();
    }
    static synchronized void provisionPortable(Context app,SpaceCloudRuntime.Profile profile,
                                                CloudOwnerRecovery.Opened owner)throws IOException{
        if(!pausedProfile(app,profile)||!owner.forArchive(profile.vaultId,profile.bucket)||!portableProvisionAllowed(app,profile))throw denied();
        SpaceCloudOwnerCustody.install(profile.vaultId,owner);
        rememberPortable(app,profile,owner.fingerprint,null);
    }
    static final class OwnerCheckpoint {
        final byte[] raw; final long epoch; final String fingerprint;
        OwnerCheckpoint(byte[] raw,CloudRoster.Verified verified){this.raw=raw;epoch=verified.epoch;fingerprint=verified.fingerprint;}
    }
    static synchronized OwnerCheckpoint ownerCheckpoint(Context app,SpaceCloudRuntime.Profile profile)throws IOException{
        KeyPair local=ownerSigner(app,profile);byte[] raw=ownCursor(app,profile);
        if(raw==null)throw denied();
        return new OwnerCheckpoint(raw,ownerRoster(app,profile,local,raw));
    }
    static synchronized void restorePortable(Context app,SpaceCloudRuntime.Profile profile,CloudOwnerRecovery.Opened recovered,
            byte[] checkpoint,long epoch,String checkpointPin)throws IOException{
        if(!pausedProfile(app,profile)||!recovered.forArchive(profile.vaultId,profile.bucket))throw denied();
        CloudRoster.Verified roster=recovered.verifyCheckpoint(checkpoint,epoch,checkpointPin);
        SharedPreferences state=prefs(app);
        String ownerPin=state.getString(value(profile.vaultId,"owner"),"");
        String portable=state.getString(value(profile.vaultId,"portable-owner"),"");
        long floor=state.getLong(value(profile.vaultId,"epoch"),0), portableFloor=state.getLong(value(profile.vaultId,"portable-floor"),0);
        if(!ownerPin.isEmpty()&&!ownerPin.equals(recovered.fingerprint)||!portable.isEmpty()&&!portable.equals(recovered.fingerprint)
                ||roster.epoch<Math.max(floor,portableFloor)
                ||roster.epoch==floor&&floor>0&&!checkpointPin.equals(state.getString(value(profile.vaultId,"roster"),""))
                ||roster.epoch==portableFloor&&portableFloor>0&&!checkpointPin.equals(state.getString(value(profile.vaultId,"portable-roster"),"")))throw denied();
        byte[] raw=ownCursor(app,profile);
        if(raw!=null){
            CloudRoster.Verified existing=ownerRoster(app,profile,recovered.owner(),raw);
            if(existing.epoch>epoch||existing.epoch==epoch&&!existing.fingerprint.equals(checkpointPin))throw denied();
        }
        // No old S3 credential, enrollment, or job activation on this path.
        // If a write/commit is interrupted, the portable signer is not usable until its fingerprint marker matches.
        // Baseline immutably signed roster is stored before it can be used to issue anything.
        SpaceCloudOwnerCustody.install(profile.vaultId,recovered);
        records(app,profile,SpaceHub.get(app).self()).save("cursor",checkpoint);
        rememberPortable(app,profile,recovered.fingerprint,roster);
    }
    private static boolean pausedProfile(Context app,SpaceCloudRuntime.Profile profile){
        SpaceCloudConfig.State state=SpaceCloudConfig.state(app);
        return state.hasProfile()&&!state.enabled&&!state.expired()&&state.generation.equals(profile.generation);
    }
    private interface Step {void run()throws Exception;}
    private static void async(SpaceCloudSettings screen,Step work){
        try{IO.execute(()->{try{work.run();}catch(Exception denied){message(screen,"Не удалось подтвердить устройство. Проверьте профиль, приглашение и подпись владельца.");}});}
        catch(RejectedExecutionException busy){message(screen,"Другая операция ещё не закончилась.");}
    }
    private static void message(Activity a,String what){a.runOnUiThread(()->{
        if(!a.isFinishing()&&!a.isDestroyed())new AlertDialog.Builder(a).setMessage(what).setPositiveButton("ОК",null).show();
    });}
    private static void output(Activity a,String title,String value){a.runOnUiThread(()->{
        if(a.isFinishing()||a.isDestroyed())return;
        TextView data=new TextView(a);data.setText(value);data.setTextIsSelectable(true);
        ScrollView scroll=new ScrollView(a);scroll.addView(data);
        new AlertDialog.Builder(a).setTitle(title).setView(scroll).setPositiveButton("Готово",null).show();
    });}
}
