package pro.veor.notes.cloudlab;

import java.io.*;
import java.security.*;
import java.util.*;

public final class CloudAdmissionTest {
    private static final String VAULT="00112233445566778899aabbccddeeff",
        ROSTER="00".repeat(32),BUCKET="synthetic-bucket",ACCESS="new-test-writer-id";
    private static final long NOW=1760000000000L, MIB=1024L*1024, GIB=1024*MIB;
    private interface Step {void run()throws IOException;}
    private static void denied(Step x)throws Exception{try{x.run();}catch(IOException no){return;}throw new AssertionError();}
    private static void check(boolean yes){if(!yes)throw new AssertionError();}
    private static KeyPair key()throws Exception{
        KeyPairGenerator keys=KeyPairGenerator.getInstance("EC");keys.initialize(256);return keys.generateKeyPair();
    }
    public static void main(String[] args)throws Exception{
        KeyPair issuer=key();
        CloudAdmission.Scope writer=new CloudAdmission.Scope(BUCKET,VAULT,ACCESS,ROSTER,CloudAdmission.PROTECTED_WRITER);
        CloudAdmission.Scope reader=new CloudAdmission.Scope(BUCKET,VAULT,"new-test-reader-id",ROSTER,CloudAdmission.READ_ONLY);
        byte[] signed=CloudAdmission.signed(writer,NOW,NOW+3600_000,NOW-1500,150*MIB,true,true,issuer.getPrivate());
        CloudAdmission.Proof proof=CloudAdmission.verify(signed,writer,issuer.getPublic(),NOW);
        denied(()->CloudAdmission.verify(signed,reader,issuer.getPublic(),NOW));
        denied(()->CloudAdmission.verify(signed,new CloudAdmission.Scope(BUCKET,VAULT,ACCESS,"11".repeat(32),
            CloudAdmission.PROTECTED_WRITER),issuer.getPublic(),NOW));
        KeyPair wrong=key();denied(()->CloudAdmission.verify(signed,writer,wrong.getPublic(),NOW));
        byte[] altered=signed.clone();altered[altered.length-1]^=1;
        denied(()->CloudAdmission.verify(altered,writer,issuer.getPublic(),NOW));
        denied(()->CloudAdmission.verify(signed,writer,issuer.getPublic(),NOW+3600_000));
        CloudAdmission.Plan yes=CloudAdmission.estimate(proof,true,List.of(7L,8*MIB+5),2,200*MIB,GIB,NOW);
        check(yes.ready&&yes.originalBytes==8*MIB+12&&yes.retainedBillable==150*MIB);
        // 8 MiB + sixteen tags, floor for tail/7-byte object, 2 descriptors,
        // four page floors (including witnessed old rows), one root floor.
        check(yes.additionalCeiling>yes.originalBytes+7*64*1024&&yes.additionalCeiling<yes.originalBytes+12*64*1024);
        check(!CloudAdmission.estimate(proof,false,List.of(7L),2,200*MIB,GIB,NOW).ready);
        check(!CloudAdmission.estimate(proof,true,List.of(7L),2,200*MIB,GIB,NOW+31*60_000).ready);
        check(!CloudAdmission.estimate(proof,true,List.of(800*MIB),2,512*MIB,GIB,NOW).ready);
        check(!CloudAdmission.estimate(proof,true,List.of(7L),2,512*MIB,-1,GIB,NOW).ready);
        check(!CloudAdmission.estimate(proof,true,List.of(17*MIB),2,512*MIB,500*MIB,GIB,NOW).ready);
        CloudAdmission.Plan resumed=CloudAdmission.estimate(proof,true,List.of(7L),2,512*MIB,128*MIB,GIB,NOW);
        check(resumed.ready&&resumed.deviceMinimum==128*MIB+resumed.additionalCeiling);
        check(!CloudAdmission.estimate(proof,true,List.of(900*MIB),2,950*MIB,GIB,NOW).ready);
        check(!CloudAdmission.estimate(proof,true,List.of(PackedFiles.FILE_MAX+1),0,950*MIB,GIB,NOW).ready);
        CloudAdmission.Proof partial=CloudAdmission.verify(
            CloudAdmission.signed(writer,NOW,NOW+3600_000,NOW,-1,false,true,issuer.getPrivate()),writer,issuer.getPublic(),NOW);
        check(!CloudAdmission.estimate(partial,true,List.of(7L),2,200*MIB,GIB,NOW).ready);
        CloudAdmission.Proof read=CloudAdmission.verify(
            CloudAdmission.signed(reader,NOW,NOW+3600_000,NOW,0,true,true,issuer.getPrivate()),reader,issuer.getPublic(),NOW);
        check(!CloudAdmission.estimate(read,true,List.of(7L),2,200*MIB,GIB,NOW).ready&&!read.protectedWriter);
        System.out.println("PASS provider scope/role/signer/expiry, partial and stale inventory/census refusal, billed object floor and estimate, independent per-device/account caps");
    }
}
