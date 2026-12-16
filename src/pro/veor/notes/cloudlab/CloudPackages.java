package pro.veor.notes.cloudlab;

import java.io.*;
import java.security.*;
import java.util.Objects;

/** Explicit provider admission and typed immutable object scope for the
 * grouped/segmented shared archive. Does not grant enrollment, consent, quota,
 * or selection of a package protocol merely because a V1 proof is valid. */
public final class CloudPackages {
    private static final String PURPOSE="notes/hf/shared-package-archive/v3";
    private static final long MAX_PILOT_GRANT_MS=7L*24*60*60*1000;
    private CloudPackages(){}

    public enum Format {
        GROUPED("grouped",1,1024*1024), SEGMENTED("segmented",2,4*(128*1024+16));
        final String path;
        final int flag,packLimit;
        Format(String path,int flag,int packLimit){this.path=path;this.flag=flag;this.packLimit=packLimit;}
    }

    public enum Kind {
        PACK("pack",3,0), TABLE("table",1,32768), READY("ready",1,32768),
        MEMBER("member",2,32768), COMMIT("commit",2,32768),
        PAGE("page",3,8192), FENCE("fence",3,8192),
        BLOCK("block",2,PackedFiles.OBJECT_MAX), DESCRIPTOR("descriptor",2,PackedFiles.DESCRIPTOR_MAX+128),
        DIRECT("direct",2,CloudIndex.ROOT_MAX+CloudIndex.SEALED);
        final String path;
        final int formats,limit;
        Kind(String path,int formats,int limit){this.path=path;this.formats=formats;this.limit=limit;}
    }

    public static final class Permit {
        final CloudAdmission.Scope provider;
        final String author;
        final long epoch,issued,expires;
        final int formats;
        final boolean writes;
        private Permit(CloudAdmission.Scope provider,String author,long epoch,long issued,long expires,int formats,boolean writes){
            this.provider=provider;this.author=author;this.epoch=epoch;this.issued=issued;this.expires=expires;
            this.formats=formats;this.writes=writes;
        }
        boolean active(long now){return now>=issued&&now<expires;}
        public boolean currentAt(long now){return active(now);}
        public long issuedAt(){return issued;}
        public boolean mixedAllowed(){return formats==3;}
        public boolean canWrite(){return writes;}
        boolean credential(String accessId){
            try{
                if(accessId==null)return false;
                CloudAdmission.Scope actual=new CloudAdmission.Scope(provider.namespace,provider.bucket,provider.vault,accessId,provider.roster,provider.role);
                return actual.hf&&provider.access.equals(actual.access);
            }catch(IllegalArgumentException denied){return false;}
        }
        public Address object(Format format,Kind kind,String cipherSHA256)throws IOException{
            require(activeObject(format,kind,cipherSHA256));
            return new Address(this,format,kind,cipherSHA256);
        }
        public Address head(long sequence,String cipherSHA256)throws IOException{
            require(sequence>0&&activeObject(Format.SEGMENTED,Kind.COMMIT,cipherSHA256));
            return new Address(this,Format.SEGMENTED,Kind.COMMIT,cipherSHA256,sequence);
        }
        String headPrefix()throws IOException{
            require((formats&Format.SEGMENTED.flag)!=0);
            return "space-v3/"+provider.vault+"/"+author+"/e"+epoch+"/segmented/commit/";
        }
        Address headFromListing(String exact)throws IOException{
            String prefix=headPrefix();
            require(exact!=null&&exact.startsWith(prefix));
            String tail=exact.substring(prefix.length());
            require(tail.matches("[0-9]{19}-[0-9a-f]{64}"));
            try{return head(Long.parseLong(tail.substring(0,19)),tail.substring(20));}
            catch(NumberFormatException invalid){throw new IOException("Package scope not admitted");}
        }
        private boolean activeObject(Format format,Kind kind,String digest){
            return format!=null&&kind!=null&&digest!=null&&digest.matches("[0-9a-f]{64}")&&
                (formats&format.flag)!=0&&(kind.formats&format.flag)!=0;
        }
    }

    /** Caller supplies a digest from verified metadata or bytes, never a path. */
    public static final class Address {
        final Permit permit;
        final Format format;
        final Kind kind;
        final String digest,key;
        final long sequence;
        private Address(Permit permit,Format format,Kind kind,String digest){this(permit,format,kind,digest,0);}
        private Address(Permit permit,Format format,Kind kind,String digest,long sequence){
            this.permit=permit;this.format=format;this.kind=kind;this.digest=digest;this.sequence=sequence;
            key="space-v3/"+permit.provider.vault+"/"+permit.author+"/e"+permit.epoch+"/"+format.path+"/"+kind.path+"/"+
                (sequence==0?"":String.format(java.util.Locale.ROOT,"%019d",sequence)+"-")+digest;
        }
        int limit(){return kind==Kind.PACK?format.packLimit:kind.limit;}
        boolean data(){return kind==Kind.PACK||kind==Kind.BLOCK;}
        int minimum(){return data()?17:28;}
        int maximumFrame(){return kind==Kind.BLOCK?PackedFiles.BLOCK+PackedFiles.TAG:128*1024+16;}
        String budgetKey(){
            String physical=HfScope.origin(permit.provider.namespace)+permit.provider.bucket+"/"+key;
            // Keep V1's single append-only ledger and accounting. This exact
            // alias never leaves the device as a provider request.
            return "space-v1/"+permit.provider.vault+"/blob/"+PackedFiles.hex(PackedFiles.hash(PackedFiles.text(PURPOSE+"/"+physical)));
        }
    }

    /** Offline deployment issuance only; verifying an existing proof is
     * necessary but does not by itself attest the separate package capability. */
    public static byte[] signSupplement(CloudAdmission.Proof existing,CloudGrant.Verified grant,String author,
                                        boolean write,long issued,long until,KeyPair issuer)throws IOException{
        require(existing!=null&&grant!=null&&author!=null&&issuer!=null);
        byte[] raw=PackageWire.wire(out->{
            out.writeUTF(PURPOSE);out.writeUTF(existing.identity);out.writeUTF(CloudGrant.fingerprint(grant.owner));
            out.writeUTF(grant.member);out.writeUTF(author);out.writeLong(grant.roster.epoch);
            out.writeByte(3);out.writeByte(write?2:1);out.writeLong(issued);out.writeLong(until);
        });
        byte[] signed=PackageWire.sign(raw,issuer.getPrivate());
        verify(signed,existing,grant,author,issuer.getPublic(),issued);
        return signed;
    }

    /** Supplement signed by the existing independent provider issuer, in
     * addition to an already verified device grant and provider proof. No
     * legacy enrollment card/evidence is itself a package supplement. */
    public static Permit verify(byte[] signed,CloudAdmission.Proof existing,CloudGrant.Verified ownerGrant,String author,
                                PublicKey issuer,long now)throws IOException{
        require(signed!=null&&signed.length>=64&&signed.length<=2048&&existing!=null&&existing.providerManaged&&
            existing.scope.hf&&ownerGrant!=null&&ownerGrant.providerManaged&&author!=null&&issuer!=null&&now>=0&&
            existing.issuerIdentity.equals(CloudGrant.fingerprint(issuer)));
        CloudAdmission.Scope provider=existing.scope;
        require(provider.bucket.equals(ownerGrant.bucket)&&provider.vault.equals(ownerGrant.roster.vault)&&
            provider.roster.equals(ownerGrant.roster.fingerprint)&&ownerGrant.expiresAt>now);
        CloudAdmission.checkPolicy(ownerGrant,existing);
        CloudRoster.Member member=ownerGrant.roster.members.get(author);
        require(member!=null&&member.reservedBytes>0);
        try(DataInputStream outer=new DataInputStream(new ByteArrayInputStream(signed))){
            int n=outer.readUnsignedShort();require(n>=8&&n<=128&&n<outer.available());
            byte[] sig=new byte[n],message=new byte[outer.available()-n];outer.readFully(sig);outer.readFully(message);
            Signature check=Signature.getInstance("SHA256withECDSA");
            check.initVerify(issuer);check.update(message);require(check.verify(sig));
            try(DataInputStream body=new DataInputStream(new ByteArrayInputStream(message))){
                require(PURPOSE.equals(body.readUTF())&&existing.identity.equals(body.readUTF())&&
                    CloudGrant.fingerprint(ownerGrant.owner).equals(body.readUTF())&&ownerGrant.member.equals(body.readUTF())&&
                    author.equals(body.readUTF())&&ownerGrant.roster.epoch==body.readLong());
                int format=body.readUnsignedByte(),role=body.readUnsignedByte();
                long issued=body.readLong(),until=body.readLong();
                require((format==1||format==2||format==3)&&(role==1||role==2)&&
                    (role==1||existing.protectedWriter&&Objects.equals(ownerGrant.member,author))&&
                    issued>=existing.issuedAt&&issued<=now&&now<until&&until<Long.MAX_VALUE&&until-issued<=MAX_PILOT_GRANT_MS&&
                    until<=existing.generationExpires&&until<=ownerGrant.expiresAt&&body.read()==-1);
                return new Permit(provider,author,ownerGrant.roster.epoch,issued,until,format,role==2);
            }
        }catch(GeneralSecurityException|IOException denied){throw new IOException("Package scope not admitted");}
    }

    static void require(boolean valid)throws IOException{if(!valid)throw new IOException("Package scope not admitted");}
}
