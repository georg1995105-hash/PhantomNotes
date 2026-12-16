package pro.veor.notes.cloudlab;

import java.io.*;
import java.security.*;
import java.util.*;
import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import static pro.veor.notes.cloudlab.CloudPackages.require;
import static pro.veor.notes.cloudlab.PackedFiles.*;

/** One authenticated per-author publication point. Immutable directory/pack
 * objects are detached until this exact signed compound is accepted. */
public final class CloudMixedHead {
    private static final String PURPOSE="notes/hf/shared-package-archive/v3/mixed-commit/";
    private static final int CAP=32768,MAX_SEGMENTED=128;
    static final int WINDOW=24;
    private static final SecureRandom RNG=new SecureRandom();
    private CloudMixedHead(){}

    /** Owner-provided bootstrap or independently stored local readback floor. */
    public static final class Checkpoint {
        public final long sequence;
        public final String digest;
        public Checkpoint(long sequence,String digest)throws IOException{
            require(sequence>=0&&(sequence==0?"".equals(digest):hashID(digest)));
            this.sequence=sequence;this.digest=digest;
        }
    }

    static final class State {
        final Checkpoint pin;
        final String previous,legacy,story,largeDigest;
        final long largeSequence;
        final BundleOpaqueDirectoryV3.Pin grouped,segmented;
        final SortedMap<String,String> members;
        private State(Checkpoint pin,String previous,String legacy,String story,BundleOpaqueDirectoryV3.Pin grouped,
                      BundleOpaqueDirectoryV3.Pin segmented,SortedMap<String,String> members,long largeSequence,String largeDigest){
            this.largeSequence=largeSequence;this.largeDigest=largeDigest;
            this.pin=pin;this.previous=previous;this.legacy=legacy;this.story=story;this.grouped=grouped;
            this.segmented=segmented;this.members=Collections.unmodifiableSortedMap(members);
        }
    }
    static final class Sealed {
        final CloudPackages.Address address;
        final byte[] wire;
        Sealed(CloudPackages.Address address,byte[] wire){this.address=address;this.wire=wire;}
    }

    static Sealed seal(CloudPackages.Permit access,CloudGrant.Verified grant,long sequence,String previous,
                       String knownV1,String story,BundleOpaqueDirectoryV3.Pin grouped,BundleSegmentedV3.Snapshot segmented,
                       long largeSequence,String largeDigest,byte[] recovery,PrivateKey writer)throws IOException{
        require(access!=null&&access.writes);
        String scope=context(access,grant);
        byte[] raw=PackageWire.wire(out->{
            out.writeUTF(scope+"head");out.writeLong(sequence);out.writeUTF(previous);
            out.writeUTF(knownV1);out.writeUTF(story);writePin(out,grouped);writePin(out,segmented==null?null:segmented.index);
            out.writeLong(largeSequence);out.writeUTF(largeDigest);
            if(segmented!=null)for(Map.Entry<String,String> member:segmented.members.entrySet()){
                out.writeUTF(member.getKey());out.writeUTF(member.getValue());
            }
        });
        byte[] signed=null;
        try{
            signed=PackageWire.sign(raw,writer);
            byte[] iv=new byte[12];RNG.nextBytes(iv);
            byte[] encrypted=crypt(Cipher.ENCRYPT_MODE,scope,recovery,iv,signed);
            require(encrypted.length+12<=CAP);
            byte[] wire=PackageWire.wire(out->{out.write(iv);out.write(encrypted);});
            Checkpoint pin=new Checkpoint(sequence,hex(hash(wire)));
            decode(access,grant,pin,wire,recovery);
            return new Sealed(access.head(pin.sequence,pin.digest),wire);
        }finally{Arrays.fill(raw,(byte)0);if(signed!=null)Arrays.fill(signed,(byte)0);}
    }

    /** Uses one bounded typed LIST only as discovery hints. Authority comes
     * only from exact objects and the valid one-author signature chain from
     * the persisted floor. Same sequence with two wire identities is a fork. */
    static final class Scan {
        final State floor,newest;
        final boolean more;
        Scan(State floor,State newest,boolean more){this.floor=floor;this.newest=newest;this.more=more;}
    }
    static State latest(CloudPackages.Permit access,CloudGrant.Verified grant,Checkpoint floor,
                        CloudPackageTransport transport,byte[] recovery)throws IOException{
        return scan(access,grant,floor,transport,recovery).newest;
    }
    interface Retention {void verify(State prior,State next)throws IOException;}
    static Scan scan(CloudPackages.Permit access,CloudGrant.Verified grant,Checkpoint floor,
                     CloudPackageTransport transport,byte[] recovery)throws IOException{
        return scan(access,grant,floor,transport,recovery,null);
    }
    static Scan scan(CloudPackages.Permit access,CloudGrant.Verified grant,Checkpoint floor,
                     CloudPackageTransport transport,byte[] recovery,Retention retention)throws IOException{
        require(floor!=null);
        State pinned=floor.sequence==0?null:open(access,grant,floor,transport,recovery);
        State last=pinned;
        CloudPackageTransport.Heads discovered=transport.discoverHeads(floor.sequence,WINDOW);
        long seq=floor.sequence;
        boolean compared=false,deferred=false;
        for(CloudPackages.Address chosen:discovered.entries){
            if(seq==chosen.sequence){require(last!=null&&last.pin.digest.equals(chosen.digest));continue;}
            require(seq<Long.MAX_VALUE&&chosen.sequence==seq+1);
            State next=open(access,grant,new Checkpoint(chosen.sequence,chosen.digest),transport,recovery);
            require(next.previous.equals(last==null?"":last.pin.digest));
            require(last==null?next.largeSequence<=1:next.largeSequence==last.largeSequence||
                last.largeSequence<Long.MAX_VALUE&&next.largeSequence==last.largeSequence+1);
            if(last!=null){
                require(last.story.equals(next.story)&&last.legacy.equals(next.legacy));
                require(last.grouped==null||next.grouped!=null&&next.grouped.rows>=last.grouped.rows);
                require(next.largeSequence>=last.largeSequence&&
                    (next.largeSequence!=last.largeSequence||next.largeDigest.equals(last.largeDigest)));
                for(Map.Entry<String,String> prev:last.members.entrySet())require(prev.getValue().equals(next.members.get(prev.getKey())));
            }
            if(retention!=null&&last!=null){
                boolean differentH=last.grouped!=null&&next.grouped!=null&&
                    (!last.grouped.root.equals(next.grouped.root)||!last.grouped.archive.equals(next.grouped.archive));
                boolean differentDirect=last.largeSequence>0&&last.largeSequence!=next.largeSequence;
                if(differentH||differentDirect){
                    // One metadata comparison per durable window. We must
                    // never skip an intermediate edge to reach a terminal
                    // snapshot, even for an author that signs both of them.
                    if(compared){deferred=true;break;}
                    retention.verify(last,next);
                    compared=true;
                }
            }
            last=next;seq=next.pin.sequence;
        }
        return new Scan(pinned,last,discovered.more||deferred);
    }

    static State open(CloudPackages.Permit access,CloudGrant.Verified grant,Checkpoint pin,
                      CloudPackageTransport transport,byte[] recovery)throws IOException{
        require(pin!=null&&pin.sequence>0);
        return decode(access,grant,pin,transport.readMetadata(access.head(pin.sequence,pin.digest)),recovery);
    }

    private static State decode(CloudPackages.Permit access,CloudGrant.Verified grant,Checkpoint pin,byte[] wire,byte[] recovery)
            throws IOException{
        require(wire!=null&&wire.length>28&&wire.length<=CAP&&pin.digest.equals(hex(hash(wire))));
        String scope=context(access,grant);
        byte[] signed=crypt(Cipher.DECRYPT_MODE,scope,recovery,Arrays.copyOf(wire,12),Arrays.copyOfRange(wire,12,wire.length));
        byte[] raw;
        try{raw=PackageWire.verify(signed,grant.roster.members.get(access.author).signingKey);}
        finally{Arrays.fill(signed,(byte)0);}
        try(DataInputStream in=new DataInputStream(new ByteArrayInputStream(raw))){
            require((scope+"head").equals(in.readUTF())&&in.readLong()==pin.sequence);
            String previous=in.readUTF(),legacy=in.readUTF(),story=in.readUTF();
            require((pin.sequence==1?previous.isEmpty():hashID(previous))&&hashID(story)&&
                (legacy.isEmpty()||legacy.matches("space-v1/"+access.provider.vault+"/catalog/"+
                    CloudIndex.pin(grant.roster.members.get(access.author).signingKey)+"/[0-9]{19}-[0-9a-f]{64}")));
            BundleOpaqueDirectoryV3.Pin grouped=readPin(in),segmented=readPin(in);
            long largeSequence=in.readLong();String largeDigest=in.readUTF();
            require(largeSequence>=0&&(largeSequence==0?largeDigest.isEmpty():hashID(largeDigest)));
            require((grouped!=null||segmented!=null||largeSequence>0)&&(grouped==null||(access.formats&1)!=0)&&
                (segmented==null||segmented.rows<=MAX_SEGMENTED&&segmented.archive.equals(story)));
            SortedMap<String,String> members=new TreeMap<>();String prior="";
            for(int i=0;segmented!=null&&i<segmented.rows;i++){
                String id=in.readUTF(),descriptor=in.readUTF();
                require(BundleOpaqueDirectoryV3.accepts(id)&&prior.compareTo(id)<0&&hashID(descriptor));
                members.put(id,descriptor);prior=id;
            }
            require(in.read()==-1);return new State(pin,previous,legacy,story,grouped,segmented,members,largeSequence,largeDigest);
        }finally{Arrays.fill(raw,(byte)0);}
    }

    private static String context(CloudPackages.Permit access,CloudGrant.Verified grant)throws IOException{
        require(access!=null&&grant!=null&&(access.formats&2)!=0&&access.epoch==grant.roster.epoch&&
            access.provider.vault.equals(grant.roster.vault)&&access.provider.roster.equals(grant.roster.fingerprint)&&
            access.provider.bucket.equals(grant.bucket)&&grant.roster.members.containsKey(access.author));
        // Physical provider + owner/roster/author, NOT the reader's access key,
        // per-device proof or credential identifier.
        return PURPOSE+HfScope.origin(access.provider.namespace)+grant.bucket+"/"+grant.roster.vault+"/"+
            CloudGrant.fingerprint(grant.owner)+"/"+grant.roster.fingerprint+"/"+access.author+"/"+access.epoch+"/";
    }
    private static void writePin(DataOutputStream out,BundleOpaqueDirectoryV3.Pin pin)throws IOException{
        out.writeByte(pin==null?0:1);
        if(pin!=null){out.writeUTF(pin.archive);out.writeUTF(pin.root);out.writeByte(pin.level);out.writeInt(pin.rows);}
    }
    private static BundleOpaqueDirectoryV3.Pin readPin(DataInputStream in)throws IOException{
        int present=in.readUnsignedByte();require(present<=1);
        return present==0?null:new BundleOpaqueDirectoryV3.Pin(in.readUTF(),in.readUTF(),in.readUnsignedByte(),in.readInt());
    }
    private static boolean hashID(String value){return value!=null&&value.matches("[0-9a-f]{64}");}
    private static byte[] crypt(int mode,String scope,byte[] recovery,byte[] iv,byte[] body)throws IOException{
        require(recovery!=null&&recovery.length==32);
        byte[] key=null;
        try{
            Mac hmac=Mac.getInstance("HmacSHA256");hmac.init(new SecretKeySpec(recovery,"HmacSHA256"));
            key=hmac.doFinal(text(scope+"commit-key"));
            Cipher cipher=Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(mode,new SecretKeySpec(key,"AES"),new GCMParameterSpec(128,iv));cipher.updateAAD(text(scope+"commit-envelope"));
            return cipher.doFinal(body);
        }catch(GeneralSecurityException denied){throw new IOException("Invalid mixed package commit");}
        finally{if(key!=null)Arrays.fill(key,(byte)0);}
    }
}
