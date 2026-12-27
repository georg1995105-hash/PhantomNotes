package pro.veor.notes.cloudlab;

import java.io.*;
import java.util.*;
import java.security.*;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import java.nio.charset.StandardCharsets;
import static pro.veor.notes.cloudlab.PackedFiles.*;

/** Entirely synthetic offline exercise of the real per-device issuer + reader.
 * Two authors go offline, then a cold viewer queries metadata and one file. */
public final class HfEnrollmentPairTest {
    private static boolean containsFixture(String value){
        return value.contains("HFAKfixture") || value.contains("credential");
    }
    // Random Base64URL ciphertext can contain "HFAK". Check the fixture markers
    // both on the wire and inside the packet. receive() verifies the signed card.
    private static boolean cleanOutput(String result,boolean admitted){
        if(!admitted)return result.isEmpty();
        if(!result.startsWith(CloudEnrollment.CARD)||containsFixture(result))return false;
        String encoded=result.substring(CloudEnrollment.CARD.length());
        if(encoded.isEmpty())return false;
        try{
            byte[] raw=Base64.getUrlDecoder().decode(encoded);
            return !containsFixture(new String(raw,StandardCharsets.ISO_8859_1));
        }catch(IllegalArgumentException invalid){return false;}
    }
    private static void write(Path path,byte[] content)throws Exception{
        Files.write(Files.createFile(path,PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------"))),content);
    }
    private static KeyPair create(Path parent,String name)throws Exception{
        KeyPair keys=CloudEnrollmentTest.ec();
        write(parent.resolve(name+".pk8"),keys.getPrivate().getEncoded());
        write(parent.resolve(name+".spki"),keys.getPublic().getEncoded());return keys;
    }
    private static final class Device {
        final KeyPair wrap,sign;
        final String id,request;
        final CloudEnrollment.Passport passport;
        final int number;
        Device(int seq)throws Exception{
            number=seq;wrap=CloudEnrollmentTest.rsa();sign=CloudEnrollmentTest.ec();
            id=String.format(Locale.ROOT,"%032x",seq);
            request=CloudEnrollment.request(id,sign,wrap.getPublic());
            passport=CloudEnrollment.verifyRequest(request);
        }
        void add(Properties p){
            String pref="member."+number+".";
            p.setProperty(pref+"passport",request);p.setProperty(pref+"name","Device-"+number);
            p.setProperty(pref+"verifiedMark",passport.mark());p.setProperty(pref+"reservedBytes",number==3?"0":"536870912");
        }
        String provision(Path parent,Properties p,boolean admitted)throws Exception{
            p.setProperty("target",passport.mark());p.setProperty("verifiedRole",number==3?"isolated-private-bucket-reader":"isolated-private-bucket-writer");
            Path cfg=parent.resolve("scope");try(Writer out=Files.newBufferedWriter(cfg)){p.store(out,null);}
            // The deliberately denied writer can exit before it ever reads stdin
            // (no writeTest evidence). Feed synthetic input from a private file so
            // a closed child pipe cannot masquerade as an issuer failure.
            Path input=Files.createTempFile(parent,"fixture-stdin-",".txt",
                PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
            try{
                byte[] fixture=text("HFAKfixture"+number+"\nnon-live-demo-credential-"+number+"\n");
                try{Files.write(input,fixture,StandardOpenOption.TRUNCATE_EXISTING);}
                finally{Arrays.fill(fixture,(byte)0);}
                Process command=new ProcessBuilder(Paths.get(System.getProperty("java.home"),"bin","java").toString(),
                    "-Xmx96m","-cp",System.getProperty("java.class.path"),ProvisionCard.class.getName(),parent.toString(),cfg.toString())
                    .redirectInput(input.toFile()).start();
                byte[] stdout=command.getInputStream().readAllBytes();
                String diagnostic=new String(command.getErrorStream().readAllBytes(),StandardCharsets.US_ASCII);
                int status=command.waitFor();
                String denial="Card not issued. Verify custody, manifest, attestation, pass and credential."+System.lineSeparator();
                test(status==(admitted?0:1),"Unexpected issuer decision");
                test(admitted?diagnostic.isEmpty():denial.equals(diagnostic),"Unexpected issuer diagnostic");
                String result=new String(stdout,StandardCharsets.US_ASCII).trim();
                test((admitted||stdout.length==0)&&cleanOutput(result,admitted),"Leak or invalid card");
                return result;
            }finally{Files.deleteIfExists(input);}
        }
        CloudEnrollment.Opened receive(String packet,PublicKey issuer)throws Exception{
            return CloudEnrollment.open(packet,id,sign.getPublic(),wrap,issuer,System.currentTimeMillis());
        }
    }
    private static String upload(String vault,Device d,CloudEnrollment.Opened grant,BucketEngineTest.Fake bucket,byte[] bytes)throws Exception{
        test(grant.allocation>0,"Reader attempted upload");
        CloudIndex index=new CloudIndex(vault,grant.seed,bucket);PackedFiles codec=new PackedFiles(vault,grant.seed,bucket);
        BucketEngineTest.Original original=new BucketEngineTest.Original(bytes);
        Scan scan=codec.scan(original,bytes.length,()->true);
        String ref=index.descriptor(codec,codec.complete(scan,List.of(codec.sendPack(original,scan,0,()->true))),()->true);
        CloudIndex.Row item=new CloudIndex.Row("same-local-id","private-demo-"+d.number+".bin","application/octet-stream","Download",ref,bytes.length,1);
        index.publish(index.stage(d.id,d.sign,1,List.of(item),()->true),()->true);return ref;
    }
    private static void installedPolicy(Path parent,Properties p,KeyPair issuer,Device phone,Device tablet,Device tv,
                                        String oldCard,long now)throws Exception{
        long year=now+365*CloudGrant.DEFAULT_TTL_MS;
        PublicKey authority=issuer.getPublic();
        try(CloudEnrollment.Opened old=phone.receive(oldCard,authority)){
            String vault=CloudEnrollment.vaultId(old.seed);
            test(old.expiresAt==now+3600000,"Legacy grant silently extended");
            CloudEnrollmentTest.denied(()->CloudGrant.restore(old.invite,vault,old.bucket,phone.id,phone.sign.getPublic(),old.ownerPin,1,year));
            p.setProperty("accessExpiresUtcMillis","provider-managed");
            phone.provision(parent,p,false); // explicit owner AND provider opt-in required
            p.setProperty("enrollment","provider-managed");
            p.setProperty("retainedBytes","1");phone.provision(parent,p,false);
            p.setProperty("retainedBytes","0");
            String card=phone.provision(parent,p,true),other=tablet.provision(parent,p,true),viewer=tv.provision(parent,p,true);
            CloudEnrollmentTest.denied(()->tablet.receive(card,authority));
            CloudEnrollmentTest.denied(()->CloudEnrollment.open(card,phone.id,phone.sign.getPublic(),phone.wrap,authority,now+CloudGrant.MANAGED_CARD_MS));
            CloudEnrollmentTest.denied(()->CloudEnrollment.open(viewer,tv.id,tv.sign.getPublic(),tv.wrap,authority,now+CloudGrant.MANAGED_CARD_MS));
            try(CloudEnrollment.Opened one=phone.receive(card,authority);
                CloudEnrollment.Opened two=tablet.receive(other,authority);
                CloudEnrollment.Opened read=tv.receive(viewer,authority)){
                test(one.expiresAt==Long.MAX_VALUE&&two.expiresAt==Long.MAX_VALUE&&!one.access.equals(two.access)&&
                     Arrays.equals(old.seed,one.seed)&&Arrays.equals(one.seed,two.seed)&&read.allocation==0,"Managed pair scope");
                CloudGrant.Verified group=CloudGrant.restore(one.invite,vault,one.bucket,phone.id,phone.sign.getPublic(),one.ownerPin,1,year);
                test(group.providerManaged&&group.roster.members.size()==3,"Managed membership not restored");
                CloudEnrollmentTest.denied(()->CloudGrant.verify(one.invite,vault,one.bucket,phone.id,phone.sign.getPublic(),one.ownerPin,1,year));
                CloudEnrollmentTest.denied(()->CloudGrant.restore(one.invite,vault,one.bucket,phone.id,phone.sign.getPublic(),one.ownerPin,2,year));
                CloudAdmission.Scope scope=new CloudAdmission.Scope(one.namespace,one.bucket,vault,one.access,
                    group.roster.fingerprint,CloudAdmission.PROTECTED_WRITER);
                CloudAdmission.Proof proof=CloudAdmission.verify(one.proof,scope,authority,year);
                CloudAdmission.checkPolicy(group,proof);
                CloudEnrollmentTest.denied(()->CloudAdmission.checkCapacity(group.roster,1));
                CloudEnrollmentTest.denied(()->CloudAdmission.checkCapacity(group.roster,Long.MAX_VALUE));
                CloudEnrollmentTest.denied(()->CloudAdmission.checkCapacity(group.roster,-1));
                test(proof.providerManaged&&proof.generationExpires==Long.MAX_VALUE&&proof.quoteExpires==now+CloudGrant.MANAGED_CARD_MS,
                     "Card/quote confused with installed grant");
                CloudEnrollmentTest.denied(()->CloudAdmission.verify(old.proof,scope,authority,year));
                CloudEnrollmentTest.denied(()->CloudAdmission.verify(two.proof,scope,authority,year));
                CloudAdmission.Approval yes=new CloudAdmission.Approval(proof.identity,proof.issuedAt,one.allocation,one.allocation);
                CloudAdmission.Approval stale=new CloudAdmission.Approval(proof.identity,proof.quoteExpires,one.allocation,one.allocation);
                test(yes.permits(proof,one.allocation,one.allocation,year)&&!yes.permits(proof,one.allocation-1,one.allocation,year)
                    &&!stale.permits(proof,one.allocation,one.allocation,year)
                    &&!CloudAdmission.estimate(proof,true,List.of(1L),0,one.allocation,group.roster.limit,year).ready,
                    "Stale quote minted a new approval or original approval expired");
                for(boolean legacyOwner:new boolean[]{false,true}){
                    String mixed=CloudEnrollment.seal(phone.passport,one.namespace,one.bucket,one.access,one.secret,one.seed,one.ownerPin,
                        legacyOwner?old.invite:one.invite,legacyOwner?one.proof:old.proof,proof.issuedAt,proof.quoteExpires,issuer.getPrivate());
                    CloudEnrollmentTest.denied(()->phone.receive(mixed,authority));
                }
                CloudEnrollmentTest.denied(()->CloudAdmission.signedManaged(scope,proof.issuedAt,0,now,0,false,issuer.getPrivate()));
                CloudEnrollmentTest.denied(()->CloudAdmission.signedManaged(scope,proof.issuedAt,0,now-CloudGrant.MANAGED_CARD_MS,0,true,issuer.getPrivate()));
                CloudAdmission.Scope nonHF=new CloudAdmission.Scope(one.bucket,vault,one.access,group.roster.fingerprint,CloudAdmission.PROTECTED_WRITER);
                CloudEnrollmentTest.denied(()->CloudAdmission.signedManaged(nonHF,proof.issuedAt,0,now,0,true,issuer.getPrivate()));
                p.setProperty("accessExpiresUtcMillis",Long.toString(year));
                try(CloudEnrollment.Opened finite=phone.receive(phone.provision(parent,p,true),authority)){
                    test(finite.expiresAt==year&&CloudAdmission.verify(finite.proof,scope,authority,year-1).generationExpires==year,
                         "Real provider deadline replaced with monthly deadline");
                    CloudEnrollmentTest.denied(()->CloudAdmission.verify(finite.proof,scope,authority,year));
                }
                p.setProperty("accessExpiresUtcMillis","0");phone.provision(parent,p,false);
            }
        }
        System.out.println("PASS: v2 two writers + viewer, short redemption, year-old approval, no stale first consent, epoch floor, scope, mixed-mode denial, legacy and actual provider expiry");
    }
    public static void main(String[] args)throws Exception{
        test(cleanOutput(CloudEnrollment.CARD+"HFAK",true),"Base64 prefix collision");
        for(String marker:new String[]{"HFAKfixture1","non-live-demo-credential-1"}){
            String encoded=Base64.getUrlEncoder().withoutPadding().encodeToString(text(marker));
            test(!cleanOutput(CloudEnrollment.CARD+marker,true)
                    &&!cleanOutput(CloudEnrollment.CARD+encoded,true),"Fixture leak missed");
        }
        test(!cleanOutput(CloudEnrollment.CARD+"HFAK",false)&&!cleanOutput("",true)
                &&!cleanOutput(CloudEnrollment.CARD+"!",true),"Invalid issuer output accepted");
        Path parent=Files.createDirectory(Paths.get(args[0],"synthetic-kit"));long now=System.currentTimeMillis();
        KeyPair issuer=create(parent,"issuer");create(parent,"owner");
        byte[] seed=new byte[32];new SecureRandom().nextBytes(seed);write(parent.resolve("recovery.bin"),seed);
        String vault=CloudEnrollment.vaultId(seed);
        Properties p=new Properties();
        p.setProperty("namespace","example-test");p.setProperty("bucket","private-test");p.setProperty("visibility","private");
        p.setProperty("members","3");p.setProperty("capBytes","1073741824");p.setProperty("epoch","1");
        p.setProperty("credential","unshared-device-only");p.setProperty("retainedBytes","0");
        p.setProperty("measuredUtcMillis",Long.toString(now));p.setProperty("accessExpiresUtcMillis",Long.toString(now+3600000));
        Device phone=new Device(1),tablet=new Device(2),tv=new Device(3);phone.add(p);tablet.add(p);tv.add(p);
        phone.provision(parent,p,false);
        p.setProperty("writeTest","simultaneous-and-serial-create-only-passed");
        String a=phone.provision(parent,p,true),b=tablet.provision(parent,p,true),c=tv.provision(parent,p,true);
        CloudEnrollmentTest.denied(()->tablet.receive(a,issuer.getPublic()));
        BucketEngineTest.Fake bucket=new BucketEngineTest.Fake();
        byte[] first=text("Synthetic device one: private data 1"),second=text("Synthetic device two: private data 2");
        try(CloudEnrollment.Opened one=phone.receive(a,issuer.getPublic());CloudEnrollment.Opened two=tablet.receive(b,issuer.getPublic())){
            test(!one.access.equals(two.access)&&Arrays.equals(one.seed,two.seed),"Not separate device credentials or different archive");
            upload(vault,phone,one,bucket,first);upload(vault,tablet,two,bucket,second);
        }
        int calls=bucket.rangeCalls,puts=bucket.puts;
        try(CloudEnrollment.Opened viewer=tv.receive(c,issuer.getPublic())){
            test(viewer.allocation==0,"Viewer given a write grant");
            CloudGrant.Verified group=CloudGrant.verify(viewer.invite,vault,viewer.bucket,tv.id,tv.sign.getPublic(),viewer.ownerPin,1,System.currentTimeMillis());
            CloudMilestones high=CloudMilestones.admitted(parent.resolve("viewer"),group.roster,true);
            CloudIndex index=new CloudIndex(vault,viewer.seed,bucket);PackedFiles codec=new PackedFiles(vault,viewer.seed,bucket);
            CloudArchiveProjection common=CloudArchiveProjection.read(index,group.roster,high,()->true);
            test(common.items.size()==2&&common.logicalBytes==first.length+second.length&&bucket.rangeCalls==calls,
                 "Eager payload or missing authorized row");
            for(CloudArchiveProjection.Entry row:common.items){
                byte[] expected=row.author.equals(phone.id)?first:second;
                try(CloudRoute route=CloudRoute.open(codec,index,row.row,null,()->true)){
                    test(Arrays.equals(route.read(0,expected.length),expected),"Cold archive mismatch");
                }
            }
            test(bucket.puts==puts&&bucket.rangeCalls>calls,"Viewer side effects");
            for(byte[] body:bucket.objects.values()){
                String raw=new String(body,StandardCharsets.ISO_8859_1);
                test(!raw.contains("private-demo")&&!raw.contains("Synthetic device"),"plaintext leak");
            }
        }
        installedPolicy(parent,p,issuer,phone,tablet,tv,a,now);
        System.out.println("PASS: real CLI + distinct sealed grants, no evidence denied; phone + tablet offline, cold TV sees 2 metadata rows, exact payload on demand, no viewer writes");
    }
}
