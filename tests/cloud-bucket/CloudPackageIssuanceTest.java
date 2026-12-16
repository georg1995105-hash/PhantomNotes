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
            !diagnostic.contains(folder.toString()),"unexpected CLI outcome or private diagnostics");
        if(pass)must(diagnostic.trim().equals("Package admission file created."),"unverified issuer success language");
        return result;
    }
    private interface Checked {void run()throws Exception;}
    private static void deny(Checked task)throws Exception{
        try{task.run();throw new AssertionError("Unexpected package evidence admission");}
        catch(IOException rejected){}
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
            run(home,manifest,access,false);
            must(Arrays.equals(fresh,Files.readAllBytes(home.resolve("first.notespkg"))),"initial overwrote signed file");
            Files.delete(home.resolve("owner.pk8")); // Exact same owner consent, no private owner key needed for renewal.
            manifest.setProperty("packageAction","renew");manifest.setProperty("packageOutputName","new-access.notespkg");
            run(home,manifest,access,true);
            byte[] update=Files.readAllBytes(home.resolve("new-access.notespkg"));
            CloudPackageCohort.Verified renewed=CloudPackageCohort.verify(update,namespace,grant,original,issuer.getPublic(),System.currentTimeMillis());
            must(entry.owner.identity.equals(renewed.owner.identity)&&!entry.revision.equals(renewed.revision)&&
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
