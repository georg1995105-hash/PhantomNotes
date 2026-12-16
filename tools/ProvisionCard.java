package pro.veor.notes.cloudlab;

import java.io.*;
import java.util.*;
import java.nio.file.*;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.security.spec.*;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import static pro.veor.notes.cloudlab.PackedFiles.*;

/** Offline only: signed provisioning runs on the trusted owner workstation,
 * never on device, CI or a public host. No API calls, body logging or URLs. */
public final class ProvisionCard {
    private static long number(Properties p,String key){return Long.parseLong(get(p,key));}
    private static String get(Properties p,String key){
        String value=p.getProperty(key,"").trim();
        if(value.isEmpty())throw new IllegalArgumentException("Required field");
        return value;
    }
    private static byte[] read(Path folder,String key)throws Exception{
        Path file=folder.resolve(key);
        if(!Files.isRegularFile(file,LinkOption.NOFOLLOW_LINKS)||Files.size(file)>128L*1024)throw new IOException();
        for(PosixFilePermission f:Files.getPosixFilePermissions(file,LinkOption.NOFOLLOW_LINKS))
            if(!f.name().startsWith("OWNER_"))throw new IOException();
        return Files.readAllBytes(file);
    }
    private static KeyPair pair(Path folder,String role)throws Exception{
        KeyFactory f=KeyFactory.getInstance("EC");byte[] key=read(folder,role+".pk8");
        try{return new KeyPair(CloudGrant.publicKey(read(folder,role+".spki")),f.generatePrivate(new PKCS8EncodedKeySpec(key)));}
        finally{Arrays.fill(key,(byte)0);}
    }
    static final class PackageFiles {
        final byte[] owner,issued;
        final String deliverySlot;
        PackageFiles(byte[] owner,byte[] issued,String deliverySlot){this.owner=owner;this.issued=issued;this.deliverySlot=deliverySlot;}
    }
    /** Existing credentials are not reissued; the proof and the one managed
     * invitation must be the exact artifacts already installed for target. */
    static PackageFiles packageFiles(Path home,Properties p,String access,long now)throws Exception{
        String namespace=get(p,"namespace"),bucket=get(p,"bucket"),vault=get(p,"vault"),target=get(p,"member");
        long epoch=number(p,"epoch");
        test(home.isAbsolute()&&Files.isDirectory(home,LinkOption.NOFOLLOW_LINKS)&&
             "isolated-typed-package-https-passed".equals(get(p,"packageProviderTest"))&&
             access!=null&&access.matches("HFAK[A-Za-z0-9_-]{4,124}"),"Package capability not approved");
        for(PosixFilePermission bit:Files.getPosixFilePermissions(home,LinkOption.NOFOLLOW_LINKS))
            test(bit.name().startsWith("OWNER_"),"Package custody directory is not private");
        PublicKey ownerKey=CloudGrant.publicKey(read(home,"owner.spki"));
        KeyPair issuer=pair(home,"issuer");
        test(!CloudGrant.fingerprint(ownerKey).equals(CloudGrant.fingerprint(issuer.getPublic())),"Check custody");
        CloudRoster.Verified roster=CloudRoster.verify(vault,epoch,ownerKey,read(home,"owner-roster.bin"));
        test(roster.epoch==epoch&&roster.members.containsKey(target),"Wrong admitted roster");
        CloudGrant.Verified device=CloudGrant.restore(read(home,"managed-invite.bin"),vault,bucket,target,
            roster.members.get(target).signingKey,CloudGrant.fingerprint(ownerKey),epoch,now);
        test(device.providerManaged&&device.roster.epoch==epoch&&device.roster.fingerprint.equals(roster.fingerprint),"Wrong installed owner grant");
        boolean writer=roster.members.get(target).reservedBytes>0;
        CloudAdmission.Scope scope=new CloudAdmission.Scope(namespace,bucket,vault,access,roster.fingerprint,
            writer?CloudAdmission.PROTECTED_WRITER:CloudAdmission.READ_ONLY);
        CloudAdmission.Proof existing=CloudAdmission.verify(read(home,"provider-evidence.bin"),scope,issuer.getPublic(),now);
        CloudAdmission.checkPolicy(device,existing);
        test(existing.providerManaged&&existing.protectedWriter==writer,"Wrong installed provider proof");
        return issuePackage(home,p,device,existing,issuer,now);
    }

    private static PackageFiles issuePackage(Path home,Properties p,CloudGrant.Verified device,
            CloudAdmission.Proof existing,KeyPair issuer,long now)throws Exception{
        String namespace=get(p,"namespace"),target=device.member;
        CloudRoster.Verified roster=device.roster;
        boolean writer=roster.members.get(target).reservedBytes>0;
        long until=number(p,"packageExpiresUtcMillis");
        test("isolated-typed-package-https-passed".equals(get(p,"packageProviderTest")),"Package capability not approved");
        test((writer?"isolated-private-bucket-writer":"isolated-private-bucket-reader").equals(get(p,"verifiedRole")),
             "Wrong package role");
        test(!writer||"simultaneous-and-serial-create-only-passed".equals(get(p,"packageWriteTest")),"No package write evidence");
        String action=get(p,"packageAction");
        boolean first="initial".equals(action);
        test(first||"renew".equals(action),"Unknown package action");
        boolean enableDelivery=p.containsKey("packageDelivery");
        test(!enableDelivery||first&&"managed-private-slot".equals(get(p,"packageDelivery")),
             "Managed delivery must be separately authorized with the initial owner policy");
        byte[] policy;
        if(first){
            // Bootstrap is an explicit choice per existing author, not an
            // inferred zero from missing historical state.
            SortedMap<String,CloudMixedHead.Checkpoint> authors=new TreeMap<>();
            for(CloudRoster.Member author:roster.members.values())if(author.reservedBytes>0){
                String boot=get(p,"bootstrap."+author.device);
                if("genesis".equals(boot))authors.put(author.device,new CloudMixedHead.Checkpoint(0,""));
                else{
                    String[] fields=boot.split(":",-1);
                    test(fields.length==2&&Long.parseLong(fields[0])>0,"Invalid owner bootstrap");
                    authors.put(author.device,new CloudMixedHead.Checkpoint(Long.parseLong(fields[0]),fields[1]));
                }
            }
            KeyPair signer=pair(home,"owner");
            policy=enableDelivery?CloudPackageCohort.signOwnerForDelivery(namespace,device,authors,signer,existing):
                CloudPackageCohort.signOwner(namespace,device,authors,signer);
        }else policy=read(home,"package-owner-policy.bin");
        CloudPackageCohort.Owner checked=CloudPackageCohort.verifyOwner(policy,namespace,device);
        SortedMap<String,byte[]> grants=new TreeMap<>();
        for(String author:checked.authors.keySet())grants.put(author,CloudPackages.signSupplement(existing,device,author,
            writer&&author.equals(target),now,until,issuer));
        byte[] issued=CloudPackageCohort.assemble(policy,grants);
        CloudPackageCohort.Verified file=CloudPackageCohort.verify(issued,namespace,device,existing,issuer.getPublic(),now);
        String slot=CloudPackageRenewal.publicationKey(file);
        test(slot==null?!p.containsKey("packageDeliveryTest"):
            "isolated-exact-private-control-get-and-publisher-isolation-passed".equals(get(p,"packageDeliveryTest")),
            "No independent private control-slot evidence");
        return new PackageFiles(first?policy:null,issued,slot);
    }

    private static void privateNew(Path file,byte[] bytes)throws IOException{
        try(OutputStream out=java.nio.channels.Channels.newOutputStream(Files.newByteChannel(file,
                EnumSet.of(StandardOpenOption.CREATE_NEW,StandardOpenOption.WRITE),
                PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------"))))){
            out.write(bytes);
        }
    }

    private static Path publicationSlot(Path target,PackageFiles files)throws IOException{
        if(files.deliverySlot==null)return null;
        Path slot=target.resolveSibling(target.getFileName().toString()+".slot");
        test(Files.notExists(slot,LinkOption.NOFOLLOW_LINKS),"Refusing overwrite");
        return slot;
    }

    private static void savePackage(Path target,Path ownerPolicy,Path slot,PackageFiles files)throws IOException{
        if(files.owner!=null)privateNew(ownerPolicy,files.owner);
        if(slot!=null)privateNew(slot,(files.deliverySlot+"\n").getBytes(StandardCharsets.US_ASCII));
        privateNew(target,files.issued);
    }

    private static void packages(String[] args){
        int result=1;
        try{
            test(args.length==3&&System.console()==null,"stdin only");
            Properties p=new Properties();
            try(Reader in=Files.newBufferedReader(Paths.get(args[2]))){p.load(in);}
            Path home=Paths.get(args[1]).toAbsolutePath().normalize();
            String output=get(p,"packageOutputName");
            test(output.matches("[A-Za-z0-9][A-Za-z0-9_-]{0,80}\\.notespkg"),"Use a new local file name");
            Path target=home.resolve(output),ownerPolicy=home.resolve("package-owner-policy.bin");
            test(Files.notExists(target,LinkOption.NOFOLLOW_LINKS)&&
                (!"initial".equals(get(p,"packageAction"))||Files.notExists(ownerPolicy,LinkOption.NOFOLLOW_LINKS)),"Refusing overwrite");
            BufferedReader in=new BufferedReader(new InputStreamReader(System.in,StandardCharsets.US_ASCII));
            String access=in.readLine();test(in.readLine()==null,"Only the access identifier is needed, never the secret");
            PackageFiles files=packageFiles(home,p,access,System.currentTimeMillis());
            savePackage(target,ownerPolicy,publicationSlot(target,files),files);
            System.out.println("Package admission file created.");result=0;
        }catch(Exception|LinkageError bad){System.err.println("Package admission not issued. Verify custody, exact installed proof and package-scope evidence.");}
        System.exit(result);
    }

    /** Initial upgrade from the still-installed Android profile. No stdin
     * credential, unwrapping secret, or reconstructed managed proof. */
    private static void recoverPackage(String[] args){
        int result=1;
        try{
            test(args.length==3&&System.console()==null,"Offline package recovery");
            Properties p=new Properties();
            try(Reader in=Files.newBufferedReader(Paths.get(args[2]))){p.load(in);}
            Path home=Paths.get(args[1]).toAbsolutePath().normalize();
            test(Files.isDirectory(home,LinkOption.NOFOLLOW_LINKS)&&"initial".equals(get(p,"packageAction")),
                "Use only for an existing managed connection's first package issuance");
            for(PosixFilePermission bit:Files.getPosixFilePermissions(home,LinkOption.NOFOLLOW_LINKS))
                test(bit.name().startsWith("OWNER_"),"Package custody directory is not private");
            String request=get(p,"packageRecoveryName"),output=get(p,"packageOutputName");
            test(request.matches("[A-Za-z0-9][A-Za-z0-9_-]{0,80}\\.notesrequest")&&
                output.matches("[A-Za-z0-9][A-Za-z0-9_-]{0,80}\\.notespkg"),"Use local file names");
            Path target=home.resolve(output),ownerPolicy=home.resolve("package-owner-policy.bin");
            test(Files.notExists(target,LinkOption.NOFOLLOW_LINKS)&&Files.notExists(ownerPolicy,LinkOption.NOFOLLOW_LINKS),
                "Refusing overwrite");
            KeyPair issuer=pair(home,"issuer");
            PublicKey owner=CloudGrant.publicKey(read(home,"owner.spki"));
            test(!CloudGrant.fingerprint(owner).equals(CloudGrant.fingerprint(issuer.getPublic())),"Check custody");
            long now=System.currentTimeMillis();
            CloudPackageRecovery.Verified receipt=CloudPackageRecovery.verify(read(home,request),get(p,"namespace"),get(p,"bucket"),
                get(p,"vault"),get(p,"member"),number(p,"epoch"),owner,issuer.getPublic(),now);
            PackageFiles files=issuePackage(home,p,receipt.grant,receipt.proof,issuer,now);
            Path slot=publicationSlot(target,files);
            privateNew(home.resolve("used-recovery-"+receipt.once),new byte[]{1});
            savePackage(target,ownerPolicy,slot,files);
            System.out.println("Package admission file created.");result=0;
        }catch(Exception|LinkageError bad){System.err.println("Package admission not issued. Verify custody and the existing-device request.");}
        System.exit(result);
    }

    public static void main(String[] args){
        if(args.length>0&&"--packages".equals(args[0])){packages(args);return;}
        if(args.length>0&&"--package-recovery".equals(args[0])){recoverPackage(args);return;}
        byte[] secret=null,seed=null;
        int exit=1;
        try{
            test(args.length==2&&System.console()==null,"stdin only");
            Properties p=new Properties();Path home=Paths.get(args[0]);
            try(Reader in=Files.newBufferedReader(Paths.get(args[1]))){p.load(in);}
            long now=System.currentTimeMillis(),stamp=number(p,"measuredUtcMillis"),retained=number(p,"retainedBytes");
            long total=number(p,"capBytes");
            test(stamp>=0&&stamp<=now&&now-stamp<=15*60*1000&&retained>=0&&retained<=total&&
                 total<=80L*1024*1024*1024&&total>0&&"private".equals(get(p,"visibility")),"Review required");
            String ns=get(p,"namespace"),bucket=get(p,"bucket"),target=get(p,"target");
            HfScope.origin(ns);
            KeyPair issuer=pair(home,"issuer"),owner=pair(home,"owner");seed=read(home,"recovery.bin");
            test(seed.length==32&&!CloudGrant.fingerprint(owner.getPublic()).equals(CloudGrant.fingerprint(issuer.getPublic())),"Check custody");
            String vault=CloudEnrollment.vaultId(seed);
            CloudEnrollment.Passport recipient=null;
            List<CloudRoster.Member> members=new ArrayList<>();
            int n=Math.toIntExact(number(p,"members"));test(n>=1&&n<=16,"Invalid roster");
            for(int i=1;i<=n;i++){
                String prefix="member."+i+".";
                CloudEnrollment.Passport v=CloudEnrollment.verifyRequest(get(p,prefix+"passport"));
                test(v.mark().equals(get(p,prefix+"verifiedMark")),"Confirm public fingerprint out of band");
                members.add(new CloudRoster.Member(v.id,get(p,prefix+"name"),v.signing,number(p,prefix+"reservedBytes")));
                if(target.equals(v.mark()))recipient=v;
            }
            test(recipient!=null,"Missing recipient");
            long epoch=number(p,"epoch");
            byte[] signed=CloudRoster.sign(vault,epoch,total,members,owner.getPrivate());
            CloudRoster.Verified roster=CloudRoster.verify(vault,epoch,owner.getPublic(),signed);
            boolean writer=roster.members.get(recipient.id).reservedBytes>0;
            test((writer?"isolated-private-bucket-writer":"isolated-private-bucket-reader").equals(get(p,"verifiedRole")),
                "Incorrect grant");
            test(!writer||"simultaneous-and-serial-create-only-passed".equals(get(p,"writeTest")),
                "No writer evidence");
            test("unshared-device-only".equals(get(p,"credential")),"Exposed access denied");
            BufferedReader stream=new BufferedReader(new InputStreamReader(System.in,StandardCharsets.US_ASCII));
            String access=stream.readLine();secret=stream.readLine().getBytes(StandardCharsets.US_ASCII);
            test(access.matches("HFAK[A-Za-z0-9_-]{4,124}")&&secret.length>=16&&secret.length<=256,"Invalid secret");
            String mode=p.getProperty("enrollment","legacy");
            boolean managed="provider-managed".equals(mode);
            test(managed||"legacy".equals(mode),"Unknown enrollment policy");
            if(managed)CloudAdmission.checkCapacity(roster,retained);
            String value=get(p,"accessExpiresUtcMillis");
            boolean noDeadline=managed&&"provider-managed".equals(value);
            long deadline=noDeadline?0:Long.parseLong(value);
            test(noDeadline||deadline>now&&deadline<Long.MAX_VALUE,"Expired access");
            long until=managed?deadline:Math.min(deadline,now+CloudGrant.ROSTER_TTL_MS);
            long expiry=Math.min(noDeadline?Long.MAX_VALUE:until,
                 writer||managed?stamp+CloudGrant.MANAGED_CARD_MS:now+CloudGrant.DEFAULT_TTL_MS);
            byte[] invite=managed?CloudGrant.makeManaged(vault,bucket,recipient.id,expiry,now,owner,signed,Collections.emptyMap()):
                 CloudGrant.make(vault,bucket,recipient.id,now+CloudGrant.DEFAULT_TTL_MS,now,owner,signed);
            CloudAdmission.Scope scope=new CloudAdmission.Scope(ns,bucket,vault,access,roster.fingerprint,
                 writer?CloudAdmission.PROTECTED_WRITER:CloudAdmission.READ_ONLY);
            byte[] proof=managed?CloudAdmission.signedManaged(scope,now,until,stamp,retained,writer,issuer.getPrivate()):
                 CloudAdmission.signed(scope,now,until,stamp,retained,true,writer,issuer.getPrivate());
            if("true".equals(p.getProperty("retainPackagePrerequisites"))){
                test(managed&&Files.isDirectory(home,LinkOption.NOFOLLOW_LINKS),"Only retain managed custody artifacts");
                for(PosixFilePermission bit:Files.getPosixFilePermissions(home,LinkOption.NOFOLLOW_LINKS))
                    test(bit.name().startsWith("OWNER_"),"Prerequisite custody directory is not private");
                String[] names={"owner-roster.bin","managed-invite.bin","provider-evidence.bin"};
                for(String name:names)test(Files.notExists(home.resolve(name),LinkOption.NOFOLLOW_LINKS),"Refusing overwrite");
                privateNew(home.resolve(names[0]),signed);privateNew(home.resolve(names[1]),invite);privateNew(home.resolve(names[2]),proof);
            }
            String card=CloudEnrollment.seal(recipient,ns,bucket,access,secret,seed,CloudGrant.fingerprint(owner.getPublic()),
                                            invite,proof,now,expiry,issuer.getPrivate());
            System.out.println(card);exit=0;
        }catch(Exception|LinkageError bad){System.err.println("Card not issued. Verify custody, manifest, attestation, pass and credential.");}
        finally{if(secret!=null)Arrays.fill(secret,(byte)0);if(seed!=null)Arrays.fill(seed,(byte)0);}
        System.exit(exit);
    }
}
