package pro.veor.notes.cloudlab;

import java.io.*;
import java.security.*;

/** Issuer-bound receipt from the original enrolled signer, not a passport.
 * The only carried artifacts are the exact managed invitation and provider
 * evidence from the installed profile; neither contains a bearer credential. */
public final class CloudPackageRecovery {
    private static final String PURPOSE="notes/hf/shared-package-recovery/v1";
    private static final long FRESH_MS=15*60*1000;
    public static final int CAP=44*1024;
    private static final SecureRandom RNG=new SecureRandom();
    private CloudPackageRecovery(){}

    public static byte[] create(String ns,CloudGrant.Verified installed,PublicKey issuer,
            KeyPair device,byte[] invitation,byte[] evidence,String proofIdentity,long now)throws IOException{
        need(installed!=null&&installed.providerManaged&&device!=null&&issuer!=null);
        byte[] nonce=new byte[32];RNG.nextBytes(nonce);
        byte[] body=PackageWire.wire(out->{
            out.writeUTF(PURPOSE);out.writeUTF(CloudGrant.fingerprint(issuer));
            out.writeUTF(ns);out.writeUTF(installed.bucket);out.writeUTF(installed.roster.vault);out.writeUTF(installed.member);
            out.writeLong(installed.roster.epoch);out.writeLong(now);out.write(nonce);
            out.writeUTF(proofIdentity);put(out,device.getPublic().getEncoded(),256);
            put(out,invitation,36*1024);put(out,evidence,4096);
        });
        byte[] signed=PackageWire.sign(body,device.getPrivate());
        Verified checked=verify(signed,ns,installed.bucket,installed.roster.vault,installed.member,
            installed.roster.epoch,installed.owner,issuer,now);
        need(checked.grant.roster.fingerprint.equals(installed.roster.fingerprint)
            &&MessageDigest.isEqual(checked.grant.signedRoster(),installed.signedRoster()));
        return signed;
    }

    static final class Verified {
        final CloudGrant.Verified grant;
        final CloudAdmission.Proof proof;
        final String once;
        Verified(CloudGrant.Verified grant,CloudAdmission.Proof proof,String once){
            this.grant=grant;this.proof=proof;this.once=once;
        }
    }

    static Verified verify(byte[] packet,String ns,String bucket,String vault,String member,long epoch,PublicKey owner,
            PublicKey issuer,long now)throws IOException {
        need(packet!=null&&packet.length<=CAP&&owner!=null&&issuer!=null&&now>=0&&epoch>0);
        try{
            HfScope.origin(ns); // independent, exact issuer-side destination, not a value from the receipt
            try(DataInputStream outer=new DataInputStream(new ByteArrayInputStream(packet))){
                int length=outer.readUnsignedShort();need(length>=8&&length<=128&&outer.skipBytes(length)==length);
                need(PURPOSE.equals(outer.readUTF())&&CloudGrant.fingerprint(issuer).equals(outer.readUTF())
                    &&ns.equals(outer.readUTF())&&bucket.equals(outer.readUTF())&&vault.equals(outer.readUTF())
                    &&member.equals(outer.readUTF())&&epoch==outer.readLong());
                long issued=outer.readLong();need(issued>=0&&issued<=now&&now-issued<FRESH_MS);
                byte[] nonce=new byte[32];outer.readFully(nonce);
                String identity=outer.readUTF();need(identity.matches("[0-9a-f]{64}"));
                PublicKey device=CloudGrant.publicKey(get(outer,256));
                byte[] invitation=get(outer,36*1024),evidence=get(outer,4096);need(outer.read()==-1);
                CloudGrant.Verified grant=CloudGrant.restore(invitation,vault,bucket,member,device,
                    CloudGrant.fingerprint(owner),epoch,now);
                need(grant.roster.epoch==epoch&&grant.providerManaged);
                // Current owner roster, not the public key claimed by an untrusted request.
                byte[] body=PackageWire.verify(packet,grant.roster.members.get(member).signingKey,CAP);
                CloudAdmission.Proof proof=CloudAdmission.recoverManaged(evidence,ns,grant,issuer,identity,now);
                // Use canonical signed body, never ECDSA representation, as replay key.
                return new Verified(grant,proof,PackedFiles.hex(PackedFiles.hash(body)));
            }
        }catch(IllegalArgumentException denied){throw new IOException("Existing package receipt rejected");}
    }

    private static void put(DataOutputStream out,byte[] bytes,int limit)throws IOException{
        need(bytes!=null&&bytes.length>0&&bytes.length<=limit);
        out.writeInt(bytes.length);out.write(bytes);
    }
    private static byte[] get(DataInputStream in,int limit)throws IOException{
        int length=in.readInt();need(length>0&&length<=limit&&length<=in.available());
        byte[] data=new byte[length];in.readFully(data);return data;
    }
    private static void need(boolean ok)throws IOException{if(!ok)throw new IOException("Existing package receipt rejected");}
}
