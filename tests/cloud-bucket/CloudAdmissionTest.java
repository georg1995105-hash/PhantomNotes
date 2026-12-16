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
    private static void continuation(CloudAdmission.Scope writer,byte[] signed,KeyPair issuer,CloudAdmission.Proof original)throws Exception{
        long approvedCap=200*MIB,allocation=512*MIB,later=NOW+31*60_000;
        CloudAdmission.Approval saved=new CloudAdmission.Approval(original.identity,NOW,approvedCap,allocation);
        CloudAdmission.Proof live=CloudAdmission.verify(signed,writer,issuer.getPublic(),later);
        check(!CloudAdmission.freshQuote(live.quoteExpires,later)&&saved.permits(live,approvedCap,allocation,later));
        // A newly accepted stale quote, moved limit, different allocation or
        // missing local approval may never reuse the old timestamp/authority.
        check(!new CloudAdmission.Approval(original.identity,later,approvedCap,allocation)
            .permits(live,approvedCap,allocation,later));
        check(!new CloudAdmission.Approval("",-1,-1,-1).permits(live,approvedCap,allocation,later));
        check(!saved.permits(live,approvedCap-1,allocation,later));
        check(!saved.permits(live,approvedCap+1,allocation,later));
        check(!saved.permits(live,approvedCap,allocation-1,later));
        check(!saved.permits(live,approvedCap,allocation+1,later));
        check(!saved.permits(live,approvedCap,0,later));
        check(!saved.permits(live,approvedCap,allocation,NOW+3600_000));
        check(!saved.permits(live,approvedCap,allocation,NOW-1));
        CloudAdmission.Scope changedScope=new CloudAdmission.Scope(BUCKET,VAULT,ACCESS,"ff".repeat(32),CloudAdmission.PROTECTED_WRITER);
        denied(()->CloudAdmission.verify(signed,changedScope,issuer.getPublic(),later));
        CloudAdmission.Proof changed=CloudAdmission.verify(CloudAdmission.signed(changedScope,NOW,NOW+3600_000,NOW,
            1,true,true,issuer.getPrivate()),changedScope,issuer.getPublic(),later);
        check(!saved.permits(changed,approvedCap,allocation,later));
        // Same scope reattested after different limits/measurement is also
        // a different proof, not an update to existing consent.
        CloudAdmission.Proof reissued=CloudAdmission.verify(CloudAdmission.signed(writer,NOW,NOW+3600_000,NOW,
            0,true,true,issuer.getPrivate()),writer,issuer.getPublic(),later);
        check(!saved.permits(reissued,approvedCap,allocation,later));
        CloudAdmission.Proof partial=CloudAdmission.verify(CloudAdmission.signed(writer,NOW,NOW+3600_000,NOW,
            -1,false,true,issuer.getPrivate()),writer,issuer.getPublic(),later);
        check(!new CloudAdmission.Approval(partial.identity,NOW,approvedCap,allocation)
            .permits(partial,approvedCap,allocation,later));
        File ledger=File.createTempFile("notes-consent-", ".journal");
        if(!ledger.delete())throw new IOException("Fixture can't reset ledger");
        try {
            // Reserve, simulate restart after the first quote expired, and test
            // that an authenticated continuation still shares the same cap.
            long smallCap=2*64*1024;
            CloudAdmission.Approval finite=new CloudAdmission.Approval(live.identity,NOW,smallCap,allocation);
            try(CloudLedger initial=new CloudLedger(ledger,smallCap,true)){
                check(finite.permits(original,smallCap,allocation,NOW));
                initial.reserve("space-v1/"+VAULT+"/meta/"+"01".repeat(32),50);
            }
            try(CloudLedger reopened=new CloudLedger(ledger,smallCap,false)){
                check(finite.permits(live,smallCap,allocation,later)&&reopened.accounted()==64*1024);
                reopened.reserve("space-v1/"+VAULT+"/meta/"+"02".repeat(32),50);
                denied(()->reopened.reserve("space-v1/"+VAULT+"/meta/"+"03".repeat(32),50));
            }
            if(!ledger.delete())throw new IOException("Fixture can't remove journal");
            denied(()->new CloudLedger(ledger,smallCap,false).close());
        } finally {java.nio.file.Files.deleteIfExists(ledger.toPath());}
        System.out.println("PASS: fixed consent resumes the known journal after 31 minutes; stale first consent, changed proof/cap, expired scope and missing journal denied");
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
        byte[] renew=CloudAdmission.signed(writer,NOW,NOW+3600_000,NOW-1500,700*MIB,true,true,issuer.getPrivate());
        CloudAdmission.Proof original=CloudAdmission.verify(renew,writer,issuer.getPublic(),NOW);
        check(!CloudAdmission.estimate(original,true,List.of(650*MIB),1,GIB,700*MIB,GIB,NOW).ready);
        CloudAdmission.Plan continued=CloudAdmission.estimateEnrolled(original,true,List.of(650*MIB),1,650*MIB,GIB,700*MIB,GIB,NOW);
        check(continued.ready&&continued.additionalCeiling==GIB-700*MIB&&continued.deviceMinimum==GIB);
        check(!CloudAdmission.estimateEnrolled(original,true,List.of(650*MIB),1,0,GIB,700*MIB,GIB,NOW).ready);
        check(!CloudAdmission.estimateEnrolled(original,false,List.of(650*MIB),1,650*MIB,GIB,700*MIB,GIB,NOW).ready);
        check(!CloudAdmission.estimateEnrolled(original,true,List.of(650*MIB),1,650*MIB,GIB,-1,GIB,NOW).ready);
        check(!CloudAdmission.estimateEnrolled(original,true,List.of(650*MIB),1,650*MIB,GIB,700*MIB,GIB,NOW+31*60_000).ready);
        check(!CloudAdmission.estimateEnrolled(original,true,List.of(650*MIB),1,650*MIB,GIB,680*MIB,GIB,NOW).ready);
        check(!CloudAdmission.estimateEnrolled(original,true,List.of(3*GIB),1,650*MIB,GIB,700*MIB,GIB,NOW).ready);
        System.out.println("PASS: signed existing 650 MiB under 1 GiB share, 700 MiB reserved, exact 324 MiB remaining, no false duplicate credit or stale/partial/foreign admission");
        continuation(writer,signed,issuer,proof);
        System.out.println("PASS provider scope/role/signer/expiry, partial and stale inventory/census refusal, billed object floor and estimate, independent per-device/account caps");
    }
}
