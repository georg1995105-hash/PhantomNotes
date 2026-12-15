package pro.veor.notes.cloudlab;

import java.io.*;
import java.security.*;
import java.security.spec.ECGenParameterSpec;
import java.util.*;

public final class OwnerRecoveryTest {
    private static final String VAULT="1".repeat(32), BUCKET="synthetic-owner-recovery";
    private static final String DEVICE="3".repeat(32);
    private static void yes(boolean value,String reason){if(!value)throw new AssertionError(reason);}
    private interface Checked {void run()throws Exception;}
    private static void reject(Checked invalid)throws Exception{
        try{invalid.run();throw new AssertionError("Accepted invalid recovery");}catch(IOException expected){}
    }
    public static void main(String[] args)throws Exception{
        byte[] kit,code,roster,newRoster;String pin,rosterPin;
        KeyPairGenerator g=KeyPairGenerator.getInstance("EC");g.initialize(new ECGenParameterSpec("secp256r1"));
        KeyPair writer=g.generateKeyPair();
        try(CloudOwnerRecovery.Prepared p=CloudOwnerRecovery.provision(VAULT,BUCKET)){
            kit=p.kit();code=p.code();pin=p.fingerprint;
            try(CloudOwnerRecovery.Opened owner=CloudOwnerRecovery.open(kit,code,VAULT,BUCKET,pin)){
                List<CloudRoster.Member> entries=Collections.singletonList(new CloudRoster.Member(DEVICE,"Device",writer.getPublic(),76000));
                roster=CloudRoster.sign(VAULT,17,100000,entries,owner.owner().getPrivate());
                newRoster=CloudRoster.sign(VAULT,18,100000,Collections.emptyList(),owner.owner().getPrivate());
                rosterPin=CloudRoster.verify(VAULT,17,owner.owner().getPublic(),roster).fingerprint;
            }
        }
        // Destination has no prior signing key/device secret/queue or app state.
        try(CloudOwnerRecovery.Opened second=CloudOwnerRecovery.open(kit,code,VAULT,BUCKET,pin)){
            CloudRoster.Verified same=second.verifyCheckpoint(roster,17,rosterPin);
            yes(same.members.get(DEVICE).reservedBytes==76000,"recipient or allocation lost");
            KeyPair signer=second.owner();
            yes(CloudGrant.fingerprint(signer.getPublic()).equals(pin),"owner pin changed");
            CloudOwnerRecovery.certificate(signer).verify(signer.getPublic());
            byte[] ticket=CloudGrant.make(VAULT,BUCKET,DEVICE,22000,21000,signer,roster);
            yes(CloudGrant.verify(ticket,VAULT,BUCKET,DEVICE,writer.getPublic(),pin,17,21000).roster.epoch==17,"existing owner protocol incompatible");
            reject(()->second.verifyCheckpoint(roster,18,rosterPin));
            reject(()->second.verifyCheckpoint(newRoster,17,rosterPin));
            reject(()->second.verifyCheckpoint(roster,17,"0".repeat(64)));
            reject(()->second.verifyCheckpoint(null,17,rosterPin));
        }
        yes(Arrays.equals(CloudOwnerRecovery.parseCode(CloudOwnerRecovery.codeText(code)),code),"code cannot be re-entered");
        String encoded=CloudOwnerRecovery.codeText(code);
        String noncanonical=encoded.substring(0,42)+"ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_".charAt(
            "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_".indexOf(encoded.charAt(42))+1);
        reject(()->CloudOwnerRecovery.parseCode(noncanonical));
        reject(()->CloudOwnerRecovery.open(kit,new byte[32],VAULT,BUCKET,pin));
        reject(()->CloudOwnerRecovery.open(kit,code,"2".repeat(32),BUCKET,pin));
        reject(()->CloudOwnerRecovery.open(kit,code,VAULT,"other-bucket",pin));
        reject(()->CloudOwnerRecovery.open(kit,code,VAULT,BUCKET,"2".repeat(64)));
        reject(()->CloudOwnerRecovery.open(Arrays.copyOf(kit,kit.length-1),code,VAULT,BUCKET,pin));
        reject(()->CloudOwnerRecovery.open(Arrays.copyOf(kit,kit.length+1),code,VAULT,BUCKET,pin));
        for(int i=0;i<kit.length;i++){byte[] altered=kit.clone();altered[i]^=1;reject(()->CloudOwnerRecovery.open(altered,code,VAULT,BUCKET,pin));}
        byte[] clone=kit.clone();try(CloudOwnerRecovery.Prepared different=CloudOwnerRecovery.provision(VAULT,BUCKET)){
            yes(!Arrays.equals(clone,different.kit())&&!pin.equals(different.fingerprint),"duplicated owner provisioning");
        }
        Arrays.fill(code,(byte)0);
        System.out.println("PASS owner kit: clean-storage restore, same pin, certificate, signed roster floor and existing tickets, scope/code/signature and every-byte tampering");
    }
}
