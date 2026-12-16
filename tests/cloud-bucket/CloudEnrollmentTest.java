package pro.veor.notes.cloudlab;

import java.io.*;
import java.util.*;
import java.security.*;
import java.security.spec.*;
import java.nio.charset.StandardCharsets;

public final class CloudEnrollmentTest {
    private static void check(boolean ok){if(!ok)throw new AssertionError();}
    interface Run{void run()throws Exception;}
    static void denied(Run op)throws Exception{try{op.run();throw new AssertionError("card accepted");}catch(IOException expected){}}
    static KeyPair ec()throws Exception{
        KeyPairGenerator gen=KeyPairGenerator.getInstance("EC");gen.initialize(new ECGenParameterSpec("secp256r1"));return gen.generateKeyPair();
    }
    static KeyPair rsa()throws Exception{
        KeyPairGenerator gen=KeyPairGenerator.getInstance("RSA");gen.initialize(2048);return gen.generateKeyPair();
    }
    public static String demo(CloudEnrollment.Passport target,KeyPair issuer,boolean writer,boolean verified,long at,String ns,String scope)throws Exception{
        KeyPair owner=ec();
        byte[] seed=new byte[32];new SecureRandom().nextBytes(seed);
        String bucket="demo-private",access="HFAKfixtureOnly",vault=CloudEnrollment.vaultId(seed);
        byte[] secret="non-live-demo-credential".getBytes(StandardCharsets.US_ASCII);
        long limit=1024L*1024*1024;
        List<CloudRoster.Member> rows=Arrays.asList(new CloudRoster.Member(target.id,"Демонстрация",target.signing,writer?limit:0));
        byte[] record=CloudRoster.sign(vault,1,limit,rows,owner.getPrivate());
        CloudRoster.Verified roster=CloudRoster.verify(vault,1,owner.getPublic(),record);
        byte[] grant=CloudGrant.make(vault,bucket,target.id,at+3600000,at,owner,record);
        byte[] proof=CloudAdmission.signed(new CloudAdmission.Scope(scope,bucket,vault,access,roster.fingerprint,
            writer?CloudAdmission.PROTECTED_WRITER:CloudAdmission.READ_ONLY),at,at+3600000,at,0,true,verified,issuer.getPrivate());
        return CloudEnrollment.seal(target,ns,bucket,access,secret,seed,CloudGrant.fingerprint(owner.getPublic()),grant,proof,
                at,at+300000,issuer.getPrivate());
    }
    public static void main(String[] args)throws Exception{
        KeyPair admin=ec(),me=ec(),wrap=rsa(),other=rsa();
        String id="0123456789abcdef0123456789abcdef",ns="example-private";long at=System.currentTimeMillis();
        String req=CloudEnrollment.request(id,me,wrap.getPublic());
        CloudEnrollment.Passport pass=CloudEnrollment.verifyRequest(req);
        denied(()->CloudEnrollment.verifyRequest(req.substring(0,120)+"!"+req.substring(121)));
        String card=demo(pass,admin,true,true,at,ns,ns),reader=demo(pass,admin,false,false,at,ns,ns),
               unverified=demo(pass,admin,true,false,at,ns,ns),foreign=demo(pass,admin,true,true,at,ns,"foreign-namespace");
        check(card.length()<2950&&!card.contains("HFAKfixtureOnly")&&!card.contains("demo-private")&&!card.contains(id));
        byte[] wiped;
        try(CloudEnrollment.Opened envelope=CloudEnrollment.open(card,id,me.getPublic(),wrap,admin.getPublic(),at)){
           check(envelope.allocation==(1L<<30)&&envelope.namespace.equals(ns));wiped=envelope.secret;
        }
        check(Arrays.equals(wiped,new byte[wiped.length]));
        try(CloudEnrollment.Opened envelope=CloudEnrollment.open(reader,id,me.getPublic(),wrap,admin.getPublic(),at)){check(envelope.allocation==0);}
        denied(()->CloudEnrollment.open(card,id,me.getPublic(),wrap,admin.getPublic(),at+310000));
        denied(()->CloudEnrollment.open(card,id,me.getPublic(),other,admin.getPublic(),at));
        denied(()->CloudEnrollment.open(card,id,me.getPublic(),wrap,ec().getPublic(),at));
        denied(()->CloudEnrollment.open(card,id,ec().getPublic(),wrap,admin.getPublic(),at));
        denied(()->CloudEnrollment.open(card+"x",id,me.getPublic(),wrap,admin.getPublic(),at));
        denied(()->CloudEnrollment.open(unverified,id,me.getPublic(),wrap,admin.getPublic(),at));
        denied(()->CloudEnrollment.open(foreign,id,me.getPublic(),wrap,admin.getPublic(),at));
        check(HfScope.gateway("example-private.s3.hf.co")&&!HfScope.gateway("example-private.s3.hf.co.fake"));
        System.out.println("PASS: HF device-only card, scoped reader + writer, expiry, key binding, wrong namespace, signer, wrapping key, proof and tamper; QR payload "+card.length()+" bytes");
    }
}
