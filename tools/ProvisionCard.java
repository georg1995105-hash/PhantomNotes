package pro.veor.notes.cloudlab;

import java.io.*;
import java.util.*;
import java.nio.file.*;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.security.spec.*;
import java.nio.file.attribute.PosixFilePermission;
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
        for(PosixFilePermission f:Files.getPosixFilePermissions(file))
            if(!f.name().startsWith("OWNER_"))throw new IOException();
        return Files.readAllBytes(file);
    }
    private static KeyPair pair(Path folder,String role)throws Exception{
        KeyFactory f=KeyFactory.getInstance("EC");byte[] key=read(folder,role+".pk8");
        try{return new KeyPair(CloudGrant.publicKey(read(folder,role+".spki")),f.generatePrivate(new PKCS8EncodedKeySpec(key)));}
        finally{Arrays.fill(key,(byte)0);}
    }
    public static void main(String[] args){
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
            String card=CloudEnrollment.seal(recipient,ns,bucket,access,secret,seed,CloudGrant.fingerprint(owner.getPublic()),
                                            invite,proof,now,expiry,issuer.getPrivate());
            System.out.println(card);exit=0;
        }catch(Exception|LinkageError bad){System.err.println("Card not issued. Verify custody, manifest, attestation, pass and credential.");}
        finally{if(secret!=null)Arrays.fill(secret,(byte)0);if(seed!=null)Arrays.fill(seed,(byte)0);}
        System.exit(exit);
    }
}
