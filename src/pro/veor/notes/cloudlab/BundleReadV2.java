package pro.veor.notes.cloudlab;

import java.io.*;
import java.security.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import static pro.veor.notes.cloudlab.CloudIndex.guard;
import static pro.veor.notes.cloudlab.PackedFiles.*;

/** Reader for the isolated proto-v2 wire. No discovery, profile admission, or
 * remote transport is provided. Live Notes only opens its existing V1 route. */
public final class BundleReadV2 {
    private static final String DOMAIN="notes/local-prototype/v2/";
    private static final int DOC=32*1024, FRAME=128*1024, GROUP=1024*1024, TAG=16;
    private BundleReadV2(){}

    /** One independently closeable read connection. Implementations must reject
     * anything but an exact HTTP 206 (incl. lengths and Content-Range) for range. */
    public interface ReadStore extends AutoCloseable {
        byte[] get(String exactAddress,int max)throws IOException;
        byte[] exactRange(String exactAddress,long offset,int count,long objectSize)throws IOException;
        @Override void close();
    }
    private static final class Scope {
        final CloudRoster.Verified roster;
        final PublicKey signer;
        final String author,prefix;
        Scope(CloudRoster.Verified roster,String author)throws IOException{
            CloudRoster.Member member=roster.members.get(author);
            require(member!=null&&member.reservedBytes>0);
            this.roster=roster;this.author=author;signer=member.signingKey;
            prefix="proto-v2/"+roster.vault+"/"+author+"/e"+roster.epoch+"/";
        }
        String domain(String purpose){return DOMAIN+purpose+"/"+roster.vault+"/"+author+"/"+roster.epoch+"/";}
        boolean address(String object,String kind){
            String parent=prefix+kind+"/";
            return object.startsWith(parent)&&digest(object.substring(parent.length()));
        }
        byte[] exact(ReadStore store,String address,BooleanSupplier live)throws IOException{
            guard(live);
            byte[] body=store.get(address,DOC);
            guard(live);
            require(body!=null&&body.length<=DOC&&address.endsWith(hex(hash(body))));
            return body;
        }
    }

    /** Package-private, fixture-only bootstrap. A caller must already hold the
     * independently witnessed exact head digest and sequence; no LIST fallback. */
    static VerifiedIndex pinnedFixtureIndex(CloudRoster.Verified roster,String author,int sequence,String expectedDigest,
                                            ReadStore store,BooleanSupplier live)throws IOException{
        require(roster!=null&&author!=null&&sequence>0&&digest(expectedDigest));
        Scope scope=new Scope(roster,author);
        byte[] wire=scope.exact(store,scope.prefix+"head/"+expectedDigest,live);
        byte[] raw=verify(wire,scope.signer);
        try(DataInputStream in=input(raw)){
            require(scope.domain("head").equals(in.readUTF())&&roster.fingerprint.equals(in.readUTF()));
            require(in.readInt()==sequence);
            int total=in.readInt(),small=in.readInt();
            String frozen=in.readUTF(),previous=in.readUTF(),legacy=in.readUTF();
            int count=in.readUnsignedShort();
            require(total>0&&total<=1024&&small>0&&small<=total&&digest(frozen)&&
                (sequence==1?previous.isEmpty():scope.address(previous,"head"))&&
                (legacy.isEmpty()||legacy.matches("space-v1/"+roster.vault+"/catalog/"+CloudIndex.pin(scope.signer)+
                    "/[0-9]{19}-[0-9a-f]{64}"))&&count>=1&&count<=128&&count<=small);
            Set<String> tables=new LinkedHashSet<>();
            for(int i=0;i<count;i++){
                String table=in.readUTF();
                require(scope.address(table,"table")&&tables.add(table));
            }
            require(in.read()==-1);guard(live);
            return new VerifiedIndex(scope,new ArrayList<>(tables),small);
        }finally{Arrays.fill(raw,(byte)0);}
    }

    static final class VerifiedIndex {
        private final Scope scope;
        private final List<String> tables;
        private final int small;
        private VerifiedIndex(Scope scope,List<String> tables,int small){this.scope=scope;this.tables=tables;this.small=small;}
        int tableCount(){return tables.size();}
        VerifiedTable tableAt(int slot,byte[] recovery,ReadStore store,BooleanSupplier live)throws IOException{
            require(slot>=0&&slot<tables.size()&&recovery!=null&&recovery.length==32);
            String key=tables.get(slot);
            byte[] wire=scope.exact(store,key,live);
            require(wire.length>28+TAG);
            byte[] token=Arrays.copyOf(wire,16),iv=Arrays.copyOfRange(wire,16,28),
                encrypted=Arrays.copyOfRange(wire,28,wire.length);
            byte[] secret=key(scope,recovery,"table-key",token),signed;
            try{signed=decrypt(secret,iv,text(scope.domain("table-envelope")),encrypted);}
            finally{Arrays.fill(secret,(byte)0);}
            byte[] raw;
            try{raw=verify(signed,scope.signer);}finally{Arrays.fill(signed,(byte)0);}
            try(DataInputStream in=input(raw)){
                require(scope.domain("table").equals(in.readUTF())&&scope.roster.fingerprint.equals(in.readUTF())&&
                    MessageDigest.isEqual(token,bytes(in,16)));
                String frozen=in.readUTF(),object=in.readUTF();
                int total=in.readInt(),count=in.readUnsignedShort();
                require(digest(frozen)&&scope.address(object,"pack")&&total>0&&total<=GROUP&&count>=1&&count<=24&&count<=small);
                Map<String,Member> rows=new HashMap<>();
                long next=0;
                for(int i=0;i<count;i++){
                    String id=in.readUTF();long offset=in.readLong();
                    int cipher=in.readInt(),clear=in.readInt();
                    byte[] plainHash=bytes(in,32),cipherHash=bytes(in,32);
                    require(id.matches("[a-z0-9-]{1,48}")&&offset==next&&clear>0&&clear<=FRAME&&
                        cipher==clear+TAG&&cipher<=total-next);
                    Member member=new Member(scope,key,token,frozen,object,total,i,id,offset,cipher,clear,plainHash,cipherHash);
                    require(rows.put(id,member)==null);next+=cipher;
                }
                require(next==total&&in.read()==-1);guard(live);
                return new VerifiedTable(rows);
            }finally{Arrays.fill(raw,(byte)0);}
        }
    }
    static final class VerifiedTable {
        private final Map<String,Member> members;
        private VerifiedTable(Map<String,Member> members){this.members=members;}
        Member member(String id)throws IOException{
            Member member=members.get(id);require(member!=null);return member;
        }
    }

    /** Opaque route minted only by an exact pinned, signed head and verified table.
     * Signed display/MIME routing metadata and live format admission are separate. */
    public static final class Member {
        private final Scope scope;
        private final String table,frozen,object,id;
        private final byte[] bundle,plainHash,cipherHash;
        private final int total,slot,cipher,clear;
        private final long offset;
        private Member(Scope scope,String table,byte[] bundle,String frozen,String object,int total,int slot,
                       String id,long offset,int cipher,int clear,byte[] plainHash,byte[] cipherHash){
            this.scope=scope;this.table=table;this.bundle=bundle;this.frozen=frozen;this.object=object;
            this.total=total;this.slot=slot;this.id=id;this.offset=offset;this.cipher=cipher;this.clear=clear;
            this.plainHash=plainHash;this.cipherHash=cipherHash;
        }
        public String token(){return table+"/"+scope.roster.fingerprint+"/"+slot;}
        public String id(){return id;}
        public String author(){return scope.author;}
        public long size(){return clear;}
        public byte[] expectedHash(){return plainHash.clone();}
        /** Consumes one read connection on both success and failure. */
        public Session open(byte[] recovery,ReadStore connection,BooleanSupplier live)throws IOException{
            if(connection==null)throw new IOException("Bundle read unavailable");
            byte[] secret=null;
            try{
                require(recovery!=null&&recovery.length==32&&live!=null);
                guard(live);
                secret=key(scope,recovery,"frame-key",bundle);
                guard(live);
                return new Session(this,secret,connection,live);
            }catch(IOException|RuntimeException failure){
                if(secret!=null)Arrays.fill(secret,(byte)0);
                connection.close();throw failure;
            }
        }
        private byte[] aad()throws IOException{
            ByteArrayOutputStream bytes=new ByteArrayOutputStream();
            try(DataOutputStream out=new DataOutputStream(bytes)){
                out.writeUTF(scope.domain("member-frame"));out.writeUTF(frozen);out.writeInt(slot);out.writeUTF(id);
                out.writeLong(offset);out.writeInt(cipher);out.writeInt(clear);out.write(plainHash);
            }
            return bytes.toByteArray();
        }
    }

    public static final class Session implements AutoCloseable {
        private final Member member;
        private final byte[] key;
        private final ReadStore store;
        private final BooleanSupplier live;
        private final AtomicBoolean closed=new AtomicBoolean();
        private byte[] page;
        private Session(Member member,byte[] key,ReadStore store,BooleanSupplier live){
            this.member=member;this.key=key;this.store=store;this.live=live;
        }
        public boolean forMember(Member expected){return member==expected;}
        private void active()throws IOException{
            if(closed.get())throw new InterruptedIOException("Bundle read closed");
            guard(live);
        }
        public synchronized byte[] read(long offset,int count)throws IOException{
            byte[] result=null;
            boolean ok=false;
            try{
                active();
                require(offset>=0&&count>=0&&count<=member.clear&&offset<=member.clear-count);
                if(count>0&&page==null){
                    byte[] ciphertext=store.exactRange(member.object,member.offset,member.cipher,member.total);
                    active();
                    require(ciphertext!=null&&ciphertext.length==member.cipher&&MessageDigest.isEqual(hash(ciphertext),member.cipherHash));
                    // Assign before checking the lease/hash: the finally wipes failed plaintext.
                    page=decrypt(key,java.nio.ByteBuffer.allocate(12).putLong(0).putInt(member.slot).array(),member.aad(),ciphertext);
                    active();
                    require(page.length==member.clear&&MessageDigest.isEqual(hash(page),member.plainHash));
                }
                result=count==0?new byte[0]:Arrays.copyOfRange(page,(int)offset,(int)offset+count);
                active();ok=true;return result;
            }finally{
                if(!ok){
                    if(result!=null)Arrays.fill(result,(byte)0);
                    wipe();close();
                }
            }
        }
        private void wipe(){if(page!=null){Arrays.fill(page,(byte)0);page=null;}}
        @Override public void close(){
            if(!closed.compareAndSet(false,true))return;
            try{store.close();} // Cancels a pending transport read before waiting for its monitor.
            finally{synchronized(this){wipe();Arrays.fill(key,(byte)0);}}
        }
    }

    private static boolean digest(String value){return value!=null&&value.matches("[0-9a-f]{64}");}
    private static void require(boolean valid)throws IOException{if(!valid)throw new IOException("Invalid bundle proof");}
    private static DataInputStream input(byte[] raw){return new DataInputStream(new ByteArrayInputStream(raw));}
    private static byte[] bytes(DataInputStream in,int length)throws IOException{
        byte[] body=new byte[length];in.readFully(body);return body;
    }
    private static byte[] verify(byte[] signed,PublicKey author)throws IOException{
        require(signed.length<=DOC);
        try(DataInputStream in=input(signed)){
            int length=in.readUnsignedShort();require(length>=8&&length<=128&&length<in.available());
            byte[] sig=bytes(in,length),raw=bytes(in,in.available());
            boolean valid=false;
            try{
                Signature verifier=Signature.getInstance("SHA256withECDSA");
                verifier.initVerify(author);verifier.update(raw);
                require(verifier.verify(sig));valid=true;return raw;
            }catch(GeneralSecurityException denied){throw new IOException("Invalid bundle signature");}
            finally{if(!valid)Arrays.fill(raw,(byte)0);}
        }
    }
    private static byte[] key(Scope scope,byte[] recovery,String purpose,byte[] bundle)throws IOException{
        try{
            Mac mac=Mac.getInstance("HmacSHA256");mac.init(new SecretKeySpec(recovery,"HmacSHA256"));
            mac.update(text(scope.domain(purpose)));return mac.doFinal(bundle);
        }catch(GeneralSecurityException fail){throw new IOException("Invalid bundle key");}
    }
    private static byte[] decrypt(byte[] key,byte[] nonce,byte[] aad,byte[] body)throws IOException{
        try{
            Cipher aes=Cipher.getInstance("AES/GCM/NoPadding");
            aes.init(Cipher.DECRYPT_MODE,new SecretKeySpec(key,"AES"),new GCMParameterSpec(128,nonce));
            aes.updateAAD(aad);return aes.doFinal(body);
        }catch(GeneralSecurityException denied){throw new IOException("Invalid bundle authentication");}
    }
}
