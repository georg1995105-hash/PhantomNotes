package pro.veor.notes.cloudlab;

import java.io.*;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.util.*;
import java.util.function.BooleanSupplier;
import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * Format 1. Content-addressed packs of independently sealed blocks. The writer
 * must verify every plaintext block against its first scan BEFORE deterministic
 * nonce use, so a mid-upload mutation cannot reuse a nonce with new plaintext.
 * All crypto uses JCA. Cloud networking and spend policy are outside this class.
 */
public final class PackedFiles {
    public static final int BLOCK=1024*1024, PER_PACK=8, TAG=16;
    public static final int OBJECT_MAX=PER_PACK*(BLOCK+TAG);
    public static final long FILE_MAX=64L*1024*BLOCK;
    static final int DESCRIPTOR_MAX=5*1024*1024;
    private static final String FORMAT="notes-bucket/packs-v1/";
    private final String prefix;
    private final SecretKeySpec master,receiptKey;
    private final Store remote;

    public interface Source {
        InputStream open()throws IOException;
        /** Stable local source revision. Return an exclusively owned buffer; caller wipes it. */
        byte[] read(long offset,int length)throws IOException;
    }
    @FunctionalInterface public interface Slice {
        /** Return an exclusively owned buffer; caller clears it. */
        byte[] read(long offset,int length)throws IOException;
    }
    /** Cloud blocks can be wider than one protected local storage request.
     * Each subread retains the caller's existing storage authorization and
     * only an exact, still-admitted block may enter hashing or encryption. */
    public static byte[] readSliced(long offset,int length,int maxSlice,Slice reader,BooleanSupplier live)throws IOException{
        test(offset>=0&&length>=0&&length<=BLOCK&&offset<=Long.MAX_VALUE-length
                &&maxSlice>0&&maxSlice<=BLOCK,"Invalid cloud source range");
        guard(live);
        byte[] whole=new byte[length];boolean exact=false;
        try{
            for(int position=0;position<length;){
                guard(live);
                int count=Math.min(maxSlice,length-position);
                byte[] part=reader.read(offset+position,count);
                try{
                    test(part!=null&&part.length==count,"Cloud source ended or changed");
                    guard(live);
                    System.arraycopy(part,0,whole,position,count);
                }finally{if(part!=null)Arrays.fill(part,(byte)0);}
                position+=count;
            }
            guard(live);exact=true;
            return whole;
        }finally{if(!exact)Arrays.fill(whole,(byte)0);}
    }
    public interface Store {
        /** Return null only for verified 'not found', never for 403/timeouts. */
        byte[] get(String fullKey,int sizeLimit)throws IOException;
        /** Immutable addressed object. Identical retries only; no DELETE provided. */
        void put(String fullKey,byte[] encrypted)throws IOException;
        byte[] range(String fullKey,long offset,int count,long total)throws IOException;
    }
    public static final class Scan {
        public final long size;
        private final byte[] whole;
        private final List<byte[]> clearHashes;
        Scan(long size,byte[] whole,List<byte[]> clearHashes){
            this.size=size;this.whole=whole;this.clearHashes=clearHashes;
        }
        public String sha256(){return hex(whole);}
        public int packs(){return ceil(clearHashes.size(),PER_PACK);}
    }
    static final class SourceChanged extends IOException {
        SourceChanged(){super("Source changed after scan");}
    }
    public static final class Pack {
        final String hash;
        final List<byte[]> cipherHashes;
        private final byte[] receipt;
        private Pack(String hash,List<byte[]> hashes,byte[] receipt){this.hash=hash;this.cipherHashes=hashes;this.receipt=receipt;}
    }
    public static final class FileVersion {
        public final long size;
        private final byte[] whole;
        private final List<Pack> packs;
        private final List<byte[]> clearHashes;
        private final String verifiedPrefix;
        private FileVersion(long size,byte[] whole,List<Pack> packs,List<byte[]> clearHashes,String verifiedPrefix){
            this.size=size;this.whole=whole;this.packs=Collections.unmodifiableList(new ArrayList<>(packs));
            this.clearHashes=Collections.unmodifiableList(new ArrayList<>(clearHashes));
            this.verifiedPrefix=verifiedPrefix;
        }
        public String sha256(){return hex(whole);}
        public byte[] expectedHash(){return whole.clone();}
        public int packCount(){return packs.size();}
        boolean verifiedFor(String prefix){return prefix.equals(verifiedPrefix);}
    }
    public PackedFiles(String vaultId,byte[] recovery,Store remote)throws IOException {
        test(vaultId!=null&&vaultId.matches("[0-9a-f]{32}")&&recovery!=null&&recovery.length==32,"Invalid key scope");
        this.prefix="space-v1/"+vaultId+"/pack/";
        // A separate HKDF purpose from catalog keys; this key is never used for encryption.
        this.master=new SecretKeySpec(hmac(hash(text(FORMAT+"extract")),recovery),"HmacSHA256");
        this.receiptKey=new SecretKeySpec(hmac(hash(text(FORMAT+"verified-receipt")),recovery),"HmacSHA256");
        this.remote=Objects.requireNonNull(remote);
    }

    public Scan scan(Source original,long size,BooleanSupplier live)throws IOException {
        test(size>=0&&size<=FILE_MAX,"File size not supported");
        MessageDigest whole=sha();List<byte[]> parts=new ArrayList<>(blocks(size));
        try(InputStream in=original.open()){
            for(int index=0;index<blocks(size);index++){
                guard(live);
                byte[] clear=new byte[bytesInBlock(size,index)];
                try{
                    fill(in,clear);whole.update(clear);parts.add(hash(clear));
                }finally{Arrays.fill(clear,(byte)0);}
            }
            test(in.read()==-1,"Source grew while scanning");
        }
        guard(live);
        return new Scan(size,whole.digest(),parts);
    }
    byte[] freeze(Scan scan)throws IOException {
        ByteArrayOutputStream data=new ByteArrayOutputStream();
        try(DataOutputStream out=new DataOutputStream(data)){
            out.writeLong(scan.size);out.write(scan.whole);
            for(byte[] hash:scan.clearHashes)out.write(hash);
        }
        return data.toByteArray();
    }
    // Only call on a CloudOutbox-authenticated plaintext record.
    Scan thaw(byte[] saved)throws IOException {
        try(DataInputStream in=new DataInputStream(new ByteArrayInputStream(saved))){
            long size=in.readLong();test(size>=0&&size<=FILE_MAX,"Invalid scan size");
            byte[] digest=new byte[32];in.readFully(digest);
            test(in.available()==32*blocks(size),"Invalid scan block table");
            List<byte[]> clear=new ArrayList<>(blocks(size));
            for(int i=0;i<blocks(size);i++){byte[] hash=new byte[32];in.readFully(hash);clear.add(hash);}
            return new Scan(size,digest,clear);
        }
    }

    /** For a durable queue, the immutable addressed pack and exact progress can
     * be reused when the job restarts. Already verified remote packs skip PUT.
     * Budget admission must cover both staged storage and verified-read traffic. */
    public Pack sendPack(Source original,Scan known,int pack,BooleanSupplier live)throws IOException {
        test(pack>=0&&pack<known.packs(),"Invalid pack index");
        SecretKeySpec fileKey=key(known.whole,known.size);
        int start=pack*PER_PACK;
        int n=Math.min(PER_PACK,known.clearHashes.size()-start);
        byte[] staged=new byte[sizeOfPack(known.size,pack)];
        try{
            int pos=0;List<byte[]> verify=new ArrayList<>(n);
            for(int i=0;i<n;i++){
                guard(live);
                int index=start+i,len=bytesInBlock(known.size,index);
                byte[] clear=original.read((long)index*BLOCK,len);
                try{
                    // This compare is compulsory before cipher.init, not an after-the-fact file check.
                    if(clear.length!=len||!MessageDigest.isEqual(known.clearHashes.get(index),hash(clear)))throw new SourceChanged();
                    byte[] sealed=crypt(Cipher.ENCRYPT_MODE,fileKey,known.whole,known.size,index,clear);
                    System.arraycopy(sealed,0,staged,pos,sealed.length);pos+=sealed.length;
                    verify.add(hash(sealed));
                }finally{Arrays.fill(clear,(byte)0);}
            }
            guard(live);
            String digest=hex(hash(staged)),key=prefix+digest;
            ImmutablePut.admit(key,staged,remote::get,remote::put,live);
            return new Pack(digest,verify,receipt(known,pack,digest,verify));
        }finally{Arrays.fill(staged,(byte)0);}
    }
    public FileVersion complete(Scan scanned,List<Pack> confirmed)throws IOException{
        test(confirmed.size()==scanned.packs(),"Transfer is incomplete");
        int left=blocks(scanned.size);
        for(int i=0;i<confirmed.size();i++){
            Pack p=confirmed.get(i);
            int n=Math.min(left,PER_PACK);
            test(p.hash.matches("[0-9a-f]{64}")&&p.cipherHashes.size()==n&&p.receipt!=null&&
                 MessageDigest.isEqual(p.receipt,receipt(scanned,i,p.hash,p.cipherHashes)),"Unverified pack receipt");
            left-=n;
        }
        return new FileVersion(scanned.size,scanned.whole.clone(),confirmed,scanned.clearHashes,prefix);
    }
    public byte[] encode(FileVersion f)throws IOException{
        ByteArrayOutputStream raw=new ByteArrayOutputStream();
        try(DataOutputStream out=new DataOutputStream(raw)){
            out.writeInt(0x504b4431);out.writeLong(f.size);out.write(f.whole);
            for(byte[] h:f.clearHashes)out.write(h);
            for(Pack pack:f.packs){
                out.write(unhex(pack.hash));
                for(byte[] h:pack.cipherHashes)out.write(h);
            }
        }
        return raw.toByteArray();
    }
    /** The caller MUST authenticate the encoded descriptor against signed catalog
     * metadata first. Format validation is not writer authentication. */
    public FileVersion decode(byte[] checked)throws IOException{
        test(checked.length<=DESCRIPTOR_MAX,"Descriptor exceeds bounds");
        try(DataInputStream in=new DataInputStream(new ByteArrayInputStream(checked))){
            test(in.readInt()==0x504b4431,"Unknown packed format");
            long size=in.readLong();
            test(size>=0&&size<=FILE_MAX,"Invalid packed length");
            byte[] whole=new byte[32];in.readFully(whole);
            int blocks=blocks(size),packs=ceil(blocks,PER_PACK),left=blocks;
            test(in.available()==(2*blocks+packs)*32,"Invalid packed table size");
            List<byte[]> plainHashes=new ArrayList<>(blocks);
            for(int i=0;i<blocks;i++){byte[] h=new byte[32];in.readFully(h);plainHashes.add(h);}
            List<Pack> refs=new ArrayList<>(packs);
            for(int p=0;p<packs;p++){
                byte[] key=new byte[32];in.readFully(key);
                int n=Math.min(left,PER_PACK);
                List<byte[]> hashes=new ArrayList<>(n);
                for(int i=0;i<n;i++){byte[] digest=new byte[32];in.readFully(digest);hashes.add(digest);}
                refs.add(new Pack(hex(key),hashes,null));left-=n;
            }
            return new FileVersion(size,whole,refs,plainHashes,null);
        }
    }

    /** Trusted candidates (a live original or voluntary exact local copy) pass
     * the authenticated plaintext block proof before any bytes get displayed. */
    public boolean exactBlock(FileVersion f,int index,byte[] bytes){
        return bytes!=null&&index>=0&&index<f.clearHashes.size()&&bytes.length==bytesInBlock(f.size,index)&&
            MessageDigest.isEqual(hash(bytes),f.clearHashes.get(index));
    }

    /** At most two exact 206 transfers for one read of up to one plaintext block. */
    public byte[] read(FileVersion f,long offset,int count,BooleanSupplier current)throws IOException{
        test(offset>=0&&offset<=f.size&&count>=0&&count<=BLOCK,"Invalid logical range");
        int n=(int)Math.min(count,f.size-offset);
        byte[] out=new byte[n];
        try{
            for(int p=0;p<n;){
                guard(current);
                int b=(int)((p+offset)/BLOCK),at=(int)((p+offset)%BLOCK);
                byte[] clear=block(f,b);
                try{
                    int take=Math.min(clear.length-at,n-p);System.arraycopy(clear,at,out,p,take);p+=take;
                }finally{Arrays.fill(clear,(byte)0);}
            }
            guard(current);return out;
        }catch(IOException|RuntimeException failure){Arrays.fill(out,(byte)0);throw failure;}
    }
    private byte[] block(FileVersion f,int index)throws IOException {
        int p=index/PER_PACK,slot=index%PER_PACK;
        int len=bytesInBlock(f.size,index)+TAG,total=sizeOfPack(f.size,p);
        Pack ref=f.packs.get(p);
        byte[] data=remote.range(prefix+ref.hash,(long)slot*(BLOCK+TAG),len,total);
        test(data!=null&&data.length==len&&MessageDigest.isEqual(hash(data),ref.cipherHashes.get(slot)),"Encrypted block mismatch");
        byte[] clear=crypt(Cipher.DECRYPT_MODE,key(f.whole,f.size),f.whole,f.size,index,data);
        if(!exactBlock(f,index,clear)){Arrays.fill(clear,(byte)0);throw new IOException("Plaintext block proof mismatch");}
        return clear;
    }
    /** Use a new private staging stream, discard on failure, then let the user
     * save/share/install only after final SHA-256. No disk access here. */
    public void copyVerified(FileVersion f,OutputStream privateStaging,BooleanSupplier current)throws IOException{
        MessageDigest whole=sha();
        for(int p=0;p<blocks(f.size);p++){
            guard(current);
            byte[] data=block(f,p);
            try{whole.update(data);privateStaging.write(data);}
            finally{Arrays.fill(data,(byte)0);}
        }
        guard(current);test(MessageDigest.isEqual(whole.digest(),f.whole),"Original digest mismatch");
    }
    /** Bound transcript for a durable outbox. The compact checked record can be
     * sealed by Android before storing; deserialized records are never trusted
     * without this HMAC and the current original's full scan. */
    public byte[] encodeReceipt(Scan scanned,int index,Pack pack)throws IOException {
        test(pack.receipt!=null&&MessageDigest.isEqual(pack.receipt,receipt(scanned,index,pack.hash,pack.cipherHashes)),
             "Unverified pack receipt");
        ByteArrayOutputStream bytes=new ByteArrayOutputStream();
        try(DataOutputStream out=new DataOutputStream(bytes)){
            out.write(unhex(pack.hash));out.writeInt(pack.cipherHashes.size());
            for(byte[] h:pack.cipherHashes)out.write(h);
            out.write(pack.receipt);
        }
        return bytes.toByteArray();
    }
    public Pack decodeReceipt(Scan scanned,int index,byte[] bytes)throws IOException{
        test(index>=0&&index<scanned.packs(),"Invalid pack index");
        int count=Math.min(PER_PACK,scanned.clearHashes.size()-index*PER_PACK);
        test(bytes.length==32+4+count*32+32,"Invalid pack receipt length");
        try(DataInputStream in=new DataInputStream(new ByteArrayInputStream(bytes))){
            byte[] raw=new byte[32];in.readFully(raw);String hash=hex(raw);
            test(in.readInt()==count,"Invalid block count in receipt");
            List<byte[]> hashes=new ArrayList<>(count);
            for(int j=0;j<count;j++){byte[] h=new byte[32];in.readFully(h);hashes.add(h);}
            byte[] proof=new byte[32];in.readFully(proof);
            test(MessageDigest.isEqual(proof,receipt(scanned,index,hash,hashes)),"Unverified pack receipt");
            return new Pack(hash,hashes,proof);
        }
    }
    private byte[] receipt(Scan known,int index,String digest,List<byte[]> hashes)throws IOException{
        try{
            Mac m=Mac.getInstance("HmacSHA256");m.init(receiptKey);m.update(text(FORMAT+"verified/"+prefix));
            m.update(ByteBuffer.allocate(12).putLong(known.size).putInt(index).array());
            m.update(known.whole);m.update(unhex(digest));
            for(byte[] h:hashes)m.update(h);
            return m.doFinal();
        }catch(GeneralSecurityException ex){throw new IOException("Packed receipt failed",ex);}
    }
    private SecretKeySpec key(byte[] whole,long size)throws IOException {
        byte[] info=ByteBuffer.allocate(32+8+1).put(whole).putLong(size).put((byte)1).array();
        try{
            Mac m=Mac.getInstance("HmacSHA256");m.init(master);m.update(text(FORMAT+"AES256-GCM/"));m.update(text(prefix));m.update(info);
            return new SecretKeySpec(m.doFinal(),"AES");
        }catch(GeneralSecurityException ex){throw new IOException("Packed key failed",ex);}
    }
    private byte[] crypt(int mode,SecretKeySpec key,byte[] whole,long size,int index,byte[] bytes)throws IOException{
        // Nonce is independent of every other encryption: the file key is derived
        // from wire purpose, vault identity, whole plaintext SHA-256 and length.
        byte[] iv=ByteBuffer.allocate(12).putInt(1).putLong(index).array();
        try{
            Cipher c=Cipher.getInstance("AES/GCM/NoPadding");
            c.init(mode,key,new GCMParameterSpec(8*TAG,iv));
            c.updateAAD(text(FORMAT+prefix));
            c.updateAAD(ByteBuffer.allocate(32+8+4).put(whole).putLong(size).putInt(index).array());
            return c.doFinal(bytes);
        }catch(GeneralSecurityException ex){throw new IOException("Packed block authentication failed",ex);}
    }
    private static int blocks(long size){return (int)((size+BLOCK-1)/BLOCK);}
    private static int ceil(int n,int d){return (n+d-1)/d;}
    private static int bytesInBlock(long size,int index){return (int)Math.min(BLOCK,size-(long)index*BLOCK);}
    private static int sizeOfPack(long size,int pack){
        int n=Math.min(blocks(size)-pack*PER_PACK,PER_PACK);
        return (int)Math.min((long)n*BLOCK,size-(long)pack*PER_PACK*BLOCK)+n*TAG;
    }
    private static void fill(InputStream in,byte[] b)throws IOException{
        for(int k=0;k<b.length;){
            int n=in.read(b,k,b.length-k);if(n<=0)throw new EOFException("Source changed during scan");k+=n;
        }
    }
    private static void guard(BooleanSupplier live)throws IOException{
        if(Thread.currentThread().isInterrupted()||!live.getAsBoolean())throw new InterruptedIOException("Cloud operation canceled or scope changed");
    }
    static void test(boolean ok,String message)throws IOException{if(!ok)throw new IOException(message);}
    static MessageDigest sha(){
        try{return MessageDigest.getInstance("SHA-256");}
        catch(NoSuchAlgorithmException e){throw new AssertionError(e);}
    }
    static byte[] hash(byte[] data){return sha().digest(data);}
    static byte[] text(String s){return s.getBytes(StandardCharsets.UTF_8);}
    private static byte[] hmac(byte[] k,byte[] b)throws IOException {
        try{Mac m=Mac.getInstance("HmacSHA256");m.init(new SecretKeySpec(k,"HmacSHA256"));return m.doFinal(b);}
        catch(GeneralSecurityException e){throw new IOException("Packed key failed",e);}
    }
    static String hex(byte[] b){
        char[] chars="0123456789abcdef".toCharArray(),out=new char[b.length*2];
        for(int i=0;i<b.length;i++){out[i*2]=chars[(b[i]&255)>>4];out[i*2+1]=chars[b[i]&15];}
        return new String(out);
    }
    static byte[] unhex(String h)throws IOException{
        test(h!=null&&h.matches("[0-9a-f]{64}"),"Invalid object id");
        byte[] b=new byte[32];for(int i=0;i<32;i++)b[i]=(byte)Integer.parseInt(h.substring(2*i,2*i+2),16);return b;
    }
}
