package pro.veor.notes.cloudlab;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.*;
import java.util.*;

/** The signed proof exists only at the enrolled device, not issuer custody.
 * Recovery issues the normal cohort from a single short signed request. */
public final class CloudPackageRecoveryTest {
    private static void must(boolean yes)throws IOException{if(!yes)throw new IOException("Recovery test mismatch");}
    private interface Checked {void run()throws Exception;}
    private static void deny(Checked task)throws Exception{
        try{task.run();}catch(IOException rejected){return;}
        throw new AssertionError("Unexpected existing-device recovery");
    }
    private static void save(Path path,byte[] bytes)throws IOException{
        Files.write(path,bytes);
        Files.setPosixFilePermissions(path,PosixFilePermissions.fromString("rw-------"));
    }
    private static void pair(Path folder,String name,KeyPair pair)throws IOException{
        save(folder.resolve(name+".spki"),pair.getPublic().getEncoded());
        save(folder.resolve(name+".pk8"),pair.getPrivate().getEncoded());
    }
    private static Process start(Path home,Properties spec,String file)throws Exception{
        Path props=home.resolve(file);
        try(Writer out=Files.newBufferedWriter(props)){spec.store(out,null);}
        Files.setPosixFilePermissions(props,PosixFilePermissions.fromString("rw-------"));
        Process p=new ProcessBuilder(Paths.get(System.getProperty("java.home"),"bin","java").toString(),"-cp",
            System.getProperty("java.class.path"),ProvisionCard.class.getName(),"--package-recovery",home.toString(),props.toString())
            .redirectErrorStream(true).start();
        p.getOutputStream().close(); // No raw access key or other input.
        return p;
    }
    private static boolean result(Process p)throws Exception{
        byte[] output;
        try(InputStream in=p.getInputStream()){output=in.readAllBytes();}
        int status=p.waitFor();
        String message=new String(output,StandardCharsets.UTF_8).trim();
        must(message.equals(status==0?"Package admission file created.":
            "Package admission not issued. Verify custody and the existing-device request."));
        return status==0;
    }
    private static void run(Path home,Properties spec,boolean accepted)throws Exception{
        must(result(start(home,spec,"candidate.properties"))==accepted);
    }

    public static void main(String[] args)throws Exception{
        Path home=Files.createTempDirectory("notes-recovery-loopback-");
        try{
            String ns="fixture-recovery-owner",vault="a".repeat(32),bucket="fixture-recovery-bucket",
                phone="b".repeat(32),viewer="c".repeat(32),rawAccess="HFAK_synthetic-recovery-inert";
            long now=System.currentTimeMillis()-1000,limit=32*1024*1024L;
            KeyPairGenerator keys=KeyPairGenerator.getInstance("EC");keys.initialize(256);
            KeyPair owner=keys.generateKeyPair(),issuer=keys.generateKeyPair(),device=keys.generateKeyPair(),
                second=keys.generateKeyPair(),other=keys.generateKeyPair();
            pair(home,"owner",owner);pair(home,"issuer",issuer);
            byte[] roster=CloudRoster.sign(vault,7,limit,Arrays.asList(
                new CloudRoster.Member(phone,"Fixture phone",device.getPublic(),limit),
                new CloudRoster.Member(viewer,"Fixture reader",second.getPublic(),0)),owner.getPrivate());
            byte[] invite=CloudGrant.makeManaged(vault,bucket,phone,now+60000,now,owner,roster,Collections.emptyMap());
            CloudGrant.Verified enrolled=CloudGrant.restore(invite,vault,bucket,phone,device.getPublic(),
                CloudGrant.fingerprint(owner.getPublic()),7,now);
            CloudAdmission.Scope scope=new CloudAdmission.Scope(ns,bucket,vault,rawAccess,enrolled.roster.fingerprint,CloudAdmission.PROTECTED_WRITER);
            byte[] evidence=CloudAdmission.signedManaged(scope,now,0,now,0,true,issuer.getPrivate());
            CloudAdmission.Proof original=CloudAdmission.verify(evidence,scope,issuer.getPublic(),now);
            byte[] request=CloudPackageRecovery.create(ns,enrolled,issuer.getPublic(),device,invite,evidence,original.identity,now);
            must(!new String(request,StandardCharsets.ISO_8859_1).contains(rawAccess));
            CloudPackageRecovery.Verified checked=CloudPackageRecovery.verify(request,ns,bucket,vault,phone,7,owner.getPublic(),issuer.getPublic(),now);
            must(checked.proof.identity.equals(original.identity)&&Arrays.equals(checked.grant.signedRoster(),roster));
            deny(()->CloudPackageRecovery.verify(request,"other-fixture",bucket,vault,phone,7,owner.getPublic(),issuer.getPublic(),now));
            deny(()->CloudPackageRecovery.verify(request,ns,"other-bucket",vault,phone,7,owner.getPublic(),issuer.getPublic(),now));
            deny(()->CloudPackageRecovery.verify(request,ns,bucket,vault,viewer,7,owner.getPublic(),issuer.getPublic(),now));
            deny(()->CloudPackageRecovery.verify(request,ns,bucket,vault,phone,8,owner.getPublic(),issuer.getPublic(),now));
            deny(()->CloudPackageRecovery.verify(request,ns,bucket,vault,phone,7,other.getPublic(),issuer.getPublic(),now));
            deny(()->CloudPackageRecovery.verify(request,ns,bucket,vault,phone,7,owner.getPublic(),other.getPublic(),now));
            deny(()->CloudPackageRecovery.verify(request,ns,bucket,vault,phone,7,owner.getPublic(),issuer.getPublic(),now+900000));
            deny(()->CloudPackageRecovery.create(ns,enrolled,issuer.getPublic(),other,invite,evidence,original.identity,now));
            deny(()->CloudPackageRecovery.create(ns,enrolled,issuer.getPublic(),device,invite,evidence,"d".repeat(64),now));
            byte[] tampered=request.clone();tampered[tampered.length-1]^=1;
            deny(()->CloudPackageRecovery.verify(tampered,ns,bucket,vault,phone,7,owner.getPublic(),issuer.getPublic(),now));
            byte[] unsignedProof=evidence.clone();unsignedProof[unsignedProof.length-1]^=1;
            deny(()->CloudPackageRecovery.create(ns,enrolled,issuer.getPublic(),device,invite,unsignedProof,original.identity,now));
            CloudAdmission.Scope readScope=new CloudAdmission.Scope(ns,bucket,vault,rawAccess,enrolled.roster.fingerprint,CloudAdmission.READ_ONLY);
            byte[] unscoped=CloudAdmission.signedManaged(readScope,now,0,now,0,false,issuer.getPrivate());
            CloudAdmission.Proof readonly=CloudAdmission.verify(unscoped,readScope,issuer.getPublic(),now);
            deny(()->CloudPackageRecovery.create(ns,enrolled,issuer.getPublic(),device,invite,unscoped,readonly.identity,now));
            Path req=home.resolve("existing.notesrequest");
            save(req,request);
            for(String absent:new String[]{"owner-roster.bin","managed-invite.bin","provider-evidence.bin"})must(Files.notExists(home.resolve(absent)));
            Properties spec=new Properties();
            spec.setProperty("namespace",ns);spec.setProperty("bucket",bucket);spec.setProperty("vault",vault);spec.setProperty("member",phone);
            spec.setProperty("epoch","7");spec.setProperty("packageAction","initial");spec.setProperty("packageRecoveryName","existing.notesrequest");
            spec.setProperty("packageOutputName","first.notespkg");spec.setProperty("verifiedRole","isolated-private-bucket-writer");
            spec.setProperty("packageWriteTest","simultaneous-and-serial-create-only-passed");
            spec.setProperty("packageProviderTest","isolated-typed-package-https-passed");
            spec.setProperty("packageExpiresUtcMillis",Long.toString(now+180_000));spec.setProperty("bootstrap."+phone,"2:"+"9".repeat(64));
            spec.setProperty("namespace","other-fixture");run(home,spec,false);spec.setProperty("namespace",ns);
            must(Files.notExists(home.resolve("first.notespkg")));
            spec.setProperty("packageDelivery","managed-private-slot");
            run(home,spec,false); // No even-local output without independent slot test evidence.
            must(Files.notExists(home.resolve("first.notespkg.slot")));
            spec.setProperty("packageDeliveryTest","isolated-exact-private-control-get-and-publisher-isolation-passed");
            Properties competing=new Properties();competing.putAll(spec);
            competing.setProperty("packageOutputName","race.notespkg");
            competing.setProperty("bootstrap."+phone,"3:"+"8".repeat(64));
            Process one=start(home,spec,"first-race.properties"),two=start(home,competing,"second-race.properties");
            boolean first=result(one),secondResult=result(two);must(first!=secondResult);
            String win=first?"first.notespkg":"race.notespkg",lost=first?"race.notespkg":"first.notespkg";
            must(Files.notExists(home.resolve(lost))&&Files.notExists(home.resolve(lost+".slot")));
            byte[] issued=Files.readAllBytes(home.resolve(win));
            CloudPackageCohort.Verified entry=CloudPackageCohort.verify(issued,ns,enrolled,original,issuer.getPublic(),System.currentTimeMillis());
            must(entry.permits.get(phone).credential(rawAccess)&&entry.permits.get(phone).canWrite()
                &&entry.owner.authors.get(phone).sequence==(first?2:3));
            Path slot=home.resolve(win+".slot");
            must(Files.readString(slot).trim().equals(CloudPackageRenewal.publicationKey(entry))
                &&Files.getPosixFilePermissions(slot).equals(PosixFilePermissions.fromString("rw-------")));
            Files.delete(home.resolve("package-owner-policy.bin")); // simulate lost local UI/policy, not replay marker loss
            spec.setProperty("packageOutputName","duplicate.notespkg");run(home,spec,false);
            must(Files.notExists(home.resolve("duplicate.notespkg"))&&Files.notExists(home.resolve("package-owner-policy.bin")));
            System.out.println("PASS: existing enrolled signer, no raw credential or old issuer artifact files, same governing proof + owner archive floor, expiry/scope/tamper/same-body concurrent replay deny, exact managed delivery slot");
        }finally{
            try(java.util.stream.Stream<Path> paths=Files.walk(home)){
                for(Path at:paths.sorted(Comparator.reverseOrder()).toArray(Path[]::new))Files.deleteIfExists(at);
            }
        }
    }
}
