package pro.veor.notes.cloudlab;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.*;
import java.util.*;

/** Exact offline executable and installed-proof consumer, with inert data
 * and ephemeral owner/provider keys. No source certificates or provider IO. */
public final class CloudPackageIssuanceTest {
    private static void must(boolean yes,String reason){if(!yes)throw new AssertionError(reason);}
    private static byte[] read(InputStream in)throws IOException{
        ByteArrayOutputStream body=new ByteArrayOutputStream();byte[] buffer=new byte[512];
        for(int n;(n=in.read(buffer))>=0;)body.write(buffer,0,n);return body.toByteArray();
    }
    private static void privateFile(Path at,byte[] content)throws IOException{
        Files.write(at,content);
        Files.setPosixFilePermissions(at,PosixFilePermissions.fromString("rw-------"));
    }
    private static void pair(Path folder,String role,KeyPair key)throws IOException{
        privateFile(folder.resolve(role+".spki"),key.getPublic().getEncoded());
        privateFile(folder.resolve(role+".pk8"),key.getPrivate().getEncoded());
    }
    private static int run(Path folder,Properties manifest,String access,boolean pass)throws Exception{
        Path spec=folder.resolve("candidate.properties");
        try(Writer target=Files.newBufferedWriter(spec)){manifest.store(target,null);}
        Files.setPosixFilePermissions(spec,PosixFilePermissions.fromString("rw-------"));
        Process p=new ProcessBuilder(Paths.get(System.getProperty("java.home"),"bin","java").toString(),"-cp",
            System.getProperty("java.class.path"),ProvisionCard.class.getName(),"--packages",folder.toString(),spec.toString())
            .redirectErrorStream(true).start();
        try(OutputStream input=p.getOutputStream()){input.write((access+"\n").getBytes(StandardCharsets.US_ASCII));}
        String diagnostic;
        try(InputStream out=p.getInputStream()){diagnostic=new String(read(out),StandardCharsets.UTF_8);}
        int result=p.waitFor();
        must((result==0)==pass&&!diagnostic.contains(access)&&!diagnostic.contains(manifest.getProperty("vault"))&&
            !diagnostic.contains(folder.toString())&&!diagnostic.contains(manifest.getProperty("member"))&&
            !diagnostic.contains("/space-control"),"unexpected CLI outcome or private diagnostics");
        if(pass)must(diagnostic.trim().equals("Package admission file created."),"unverified issuer success language");
        return result;
    }
    private interface Checked {void run()throws Exception;}
    private static void deny(Checked task)throws Exception{
        try{task.run();throw new AssertionError("Unexpected package evidence admission");}
        catch(IOException rejected){}
    }
    private static void testDelivery(Path home,Properties defaults,String access,String namespace,String vault,CloudGrant.Verified grant,
                                     CloudAdmission.Proof original,KeyPair issuer,CloudPackageCohort.Verified manual,long now)throws Exception{
        Path managed=Files.createDirectory(home.resolve("managed-delivery"),PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));
        for(String file:Arrays.asList("owner.spki","owner.pk8","issuer.spki","issuer.pk8","owner-roster.bin","managed-invite.bin","provider-evidence.bin"))
            privateFile(managed.resolve(file),Files.readAllBytes(home.resolve(file)));
        Properties p=new Properties();p.putAll(defaults);
        p.setProperty("packageOutputName","managed-first.notespkg");
        p.setProperty("packageDelivery","managed-private-slot");
        run(managed,p,access,false);
        Path output=managed.resolve("managed-first.notespkg"),address=managed.resolve("managed-first.notespkg.slot"),
            policy=managed.resolve("package-owner-policy.bin");
        must(Files.notExists(output)&&Files.notExists(address)&&Files.notExists(policy),"unproved control issuer created artifacts");
        p.setProperty("packageDeliveryTest","isolated-exact-private-control-get-and-publisher-isolation-passed");
        p.setProperty("packageDelivery","typo-managed-private-slot");
        run(managed,p,access,false);
        p.setProperty("packageDelivery","managed-private-slot");
        privateFile(address,new byte[]{1,2,3});
        run(managed,p,access,false); // Sidecar collision checked before any generation state is installed.
        must(Files.notExists(output)&&Files.notExists(policy)&&Arrays.equals(Files.readAllBytes(address),new byte[]{1,2,3}),
            "sidecar collision installed partial evidence");
        Files.delete(address);
        run(managed,p,access,true);
        byte[] initial=Files.readAllBytes(output),ownerPolicy=Files.readAllBytes(policy);
        CloudPackageCohort.Verified armed=CloudPackageCohort.verify(initial,namespace,grant,original,issuer.getPublic(),System.currentTimeMillis());
        String exact="space-control/v3/package-renewal/"+vault+"/"+grant.member+"/"+original.identity+"/"+armed.owner.identity;
        must(!manual.owner.identity.equals(armed.owner.identity)&&CloudPackageRenewal.publicationKey(armed).equals(exact)&&
            Files.readString(address).equals(exact+"\n")&&Files.getPosixFilePermissions(address).equals(PosixFilePermissions.fromString("rw-------")),
            "qualified initial package did not emit its private exact slot");
        Files.delete(managed.resolve("owner.pk8"));
        p.setProperty("packageAction","renew");p.setProperty("packageOutputName","managed-next.notespkg");
        p.setProperty("packageExpiresUtcMillis",Long.toString(now+360_000));
        run(managed,p,access,false); // Renew must not accept even the same explicit opt-in flag.
        p.remove("packageDelivery");
        p.remove("packageDeliveryTest");
        run(managed,p,access,false); // Publishing qualification applies per issuance.
        p.setProperty("packageDeliveryTest","isolated-exact-private-control-get-and-publisher-isolation-passed");
        run(managed,p,access,true);
        byte[] successor=Files.readAllBytes(managed.resolve("managed-next.notespkg"));
        CloudPackageCohort.Verified next=CloudPackageCohort.verify(successor,namespace,grant,original,issuer.getPublic(),System.currentTimeMillis());
        must(Files.readString(managed.resolve("managed-next.notespkg.slot")).equals(exact+"\n")&&
            Arrays.equals(ownerPolicy,Files.readAllBytes(policy))&&CloudPackageRenewal.publicationKey(next).equals(exact)&&
            next.owner.identity.equals(armed.owner.identity)&&next.permits.get(grant.member).issuedAt()>armed.permits.get(grant.member).issuedAt()&&
            next.permits.get(grant.member).canWrite()&&next.owner.authors.get(grant.member).digest.equals(armed.owner.authors.get(grant.member).digest),
            "issuer-only managed renewal changed slot, owner policy, role or floor");
        System.out.println("PASS: explicit verified initial managed-delivery CLI, issuer-only same-slot renewal, private location, no retrofit or overwrite");
    }

    public static void main(String[] args)throws Exception{
        Path home=Files.createTempDirectory("notes-admission-synthetic-");
        try{
            String namespace="private-fixture",bucket="package-private-fixture",vault="a".repeat(32),device="b".repeat(32),viewer="c".repeat(32);
            String access="HFAK_inert-public-ci-key",different="HFAK_other-inert-ci-key";long cap=32L*1024*1024,now=System.currentTimeMillis()-1000;
            KeyPairGenerator gen=KeyPairGenerator.getInstance("EC");gen.initialize(256);
            KeyPair owner=gen.generateKeyPair(),issuer=gen.generateKeyPair(),phone=gen.generateKeyPair(),display=gen.generateKeyPair();
            pair(home,"owner",owner);pair(home,"issuer",issuer);
            byte[] roster=CloudRoster.sign(vault,7,cap,Arrays.asList(new CloudRoster.Member(device,"Synthetic phone",phone.getPublic(),cap),
                new CloudRoster.Member(viewer,"Synthetic viewer",display.getPublic(),0)),owner.getPrivate());
            privateFile(home.resolve("owner-roster.bin"),roster);
            byte[] invite=CloudGrant.makeManaged(vault,bucket,device,now+60000,now,owner,roster,Collections.emptyMap());
            privateFile(home.resolve("managed-invite.bin"),invite);
            CloudGrant.Verified grant=CloudGrant.restore(invite,vault,bucket,device,phone.getPublic(),CloudGrant.fingerprint(owner.getPublic()),7,now);
            CloudAdmission.Scope scope=new CloudAdmission.Scope(namespace,bucket,vault,access,grant.roster.fingerprint,CloudAdmission.PROTECTED_WRITER);
            byte[] installed=CloudAdmission.signedManaged(scope,now,0,now,0,true,issuer.getPrivate());
            privateFile(home.resolve("provider-evidence.bin"),installed);
            CloudAdmission.Proof original=CloudAdmission.verify(installed,scope,issuer.getPublic(),now);
            Properties manifest=new Properties();
            manifest.setProperty("namespace",namespace);manifest.setProperty("bucket",bucket);manifest.setProperty("vault",vault);
            manifest.setProperty("member",device);manifest.setProperty("epoch","7");
            manifest.setProperty("verifiedRole","isolated-private-bucket-writer");
            manifest.setProperty("packageWriteTest","simultaneous-and-serial-create-only-passed");
            manifest.setProperty("packageProviderTest","isolated-typed-package-https-passed");
            manifest.setProperty("bootstrap."+device,"3:"+"9".repeat(64));
            manifest.setProperty("packageExpiresUtcMillis",Long.toString(now+180_000));
            manifest.setProperty("packageAction","initial");manifest.setProperty("packageOutputName","first.notespkg");
            run(home,manifest,different,false);
            must(Files.notExists(home.resolve("first.notespkg"))&&Files.notExists(home.resolve("package-owner-policy.bin")),"wrong credential wrote files");
            run(home,manifest,access,true);
            byte[] fresh=Files.readAllBytes(home.resolve("first.notespkg"));
            CloudPackageCohort.Verified entry=CloudPackageCohort.verify(fresh,namespace,grant,original,issuer.getPublic(),System.currentTimeMillis());
            must(entry.owner.authors.get(device).sequence==3&&entry.permits.get(device).canWrite(),"initial owner floor or writer role changed");
            must(CloudPackageRenewal.publicationKey(entry)==null&&Files.notExists(home.resolve("first.notespkg.slot")),
                "manual cohort was silently opted in");
            testDelivery(home,manifest,access,namespace,vault,grant,original,issuer,entry,now);
            run(home,manifest,access,false);
            must(Arrays.equals(fresh,Files.readAllBytes(home.resolve("first.notespkg"))),"initial overwrote signed file");
            Files.delete(home.resolve("owner.pk8")); // Exact same owner consent, no private owner key needed for renewal.
            manifest.setProperty("packageAction","renew");manifest.setProperty("packageOutputName","new-access.notespkg");
            manifest.setProperty("packageDelivery","managed-private-slot");
            run(home,manifest,access,false);
            must(Files.notExists(home.resolve("new-access.notespkg")),"retrofit wrote renewed cohort");
            manifest.remove("packageDelivery");
            run(home,manifest,access,true);
            byte[] update=Files.readAllBytes(home.resolve("new-access.notespkg"));
            CloudPackageCohort.Verified renewed=CloudPackageCohort.verify(update,namespace,grant,original,issuer.getPublic(),System.currentTimeMillis());
            must(CloudPackageRenewal.publicationKey(renewed)==null&&Files.notExists(home.resolve("new-access.notespkg.slot"))&&
                entry.owner.identity.equals(renewed.owner.identity)&&!entry.revision.equals(renewed.revision)&&
                renewed.permits.get(device).issuedAt()>entry.permits.get(device).issuedAt()&&
                renewed.owner.authors.get(device).digest.equals(entry.owner.authors.get(device).digest),"renewal rotated consent/floor or reused issuance");
            byte[] altered=update.clone();altered[altered.length-1]^=1;
            deny(()->CloudPackageCohort.verify(altered,namespace,grant,original,issuer.getPublic(),System.currentTimeMillis()));
            deny(()->CloudPackageCohort.verify(update,"other-namespace",grant,original,issuer.getPublic(),System.currentTimeMillis()));
            CloudGrant.Verified other=CloudGrant.restore(CloudGrant.makeManaged(vault,bucket,viewer,now+60000,now,owner,roster,
                Collections.emptyMap()),vault,bucket,viewer,display.getPublic(),CloudGrant.fingerprint(owner.getPublic()),7,now);
            deny(()->CloudPackageCohort.verify(update,namespace,other,original,issuer.getPublic(),System.currentTimeMillis()));
            must(Files.getPosixFilePermissions(home.resolve("new-access.notespkg")).equals(PosixFilePermissions.fromString("rw-------")),
                "supplement exposed outside owner custody");
            System.out.println("PASS: actual offline CLI issue+issuer-only renewal, unchanged owner floor, same credential scope, no re-pair, generic diagnostics");
        }finally{
            try(java.util.stream.Stream<Path> paths=Files.walk(home)){
                for(Path at:paths.sorted(Comparator.reverseOrder()).toArray(Path[]::new))Files.deleteIfExists(at);
            }
        }
    }
}
