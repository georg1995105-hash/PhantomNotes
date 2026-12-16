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
            Process command=new ProcessBuilder(Paths.get(System.getProperty("java.home"),"bin","java").toString(),
                    "-Xmx96m","-cp",System.getProperty("java.class.path"),ProvisionCard.class.getName(),parent.toString(),cfg.toString())
                .redirectError(ProcessBuilder.Redirect.DISCARD).start();
            try(OutputStream in=command.getOutputStream()){in.write(text("HFAKfixture"+number+"\nnon-live-demo-credential-"+number+"\n"));}
            String result=new String(command.getInputStream().readAllBytes(),StandardCharsets.US_ASCII).trim();
            test((command.waitFor()==0)==admitted,"Unexpected issuer decision");
            test(!result.contains("credential")&&!result.contains("HFAK")&&(admitted?result.startsWith(CloudEnrollment.CARD):result.isEmpty()),
                 "Leak or invalid card");return result;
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
    public static void main(String[] args)throws Exception{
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
        System.out.println("PASS: real CLI + distinct sealed grants, no evidence denied; phone + tablet offline, cold TV sees 2 metadata rows, exact payload on demand, no viewer writes");
    }
}
