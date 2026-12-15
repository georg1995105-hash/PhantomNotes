package pro.veor.notes.cloudlab;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.*;
import java.util.*;
import javax.crypto.*;
import javax.crypto.spec.*;

/**
 * Pure JVM research module, not part of the Android build. No endpoint, account
 * creation, scheduler, deletion, external networking or credential handling.
 */
final class Vault {
    static final int CHUNK = 1024 * 1024, TAG = 16, NONCE = 12;
    static final long FILE_LIMIT = 8L * 1024 * CHUNK;
    static final int MANIFEST_LIMIT = 2 * CHUNK, FILES_LIMIT = 10_000, HISTORY_LIMIT = 2048;
    private static final byte[] EMPTY = new byte[0];
    private static final int CATALOG_V2=0x4e565302;

    /** Provider adapter supports only immutable keys. GET and LIST must enforce
     * bounds during transport, not after reading an unbounded response. */
    interface Store {
        void put(String key, byte[] ciphertext) throws IOException;
        byte[] get(String key, int maxBytes) throws IOException;
        List<String> list(String prefix, int maxKeys) throws IOException;
    }
    static final class Entry {
        final String source, id, revision, name, mime, path;
        final long size, modified;
        private final byte[] sha;
        private final List<String> chunks;
        final String representation;
        private Entry(String source, String id, String revision, String name, String mime,
                      String path,long modified,long size, byte[] sha, List<String> chunks) {
            this.path=path;this.modified=modified;
            this.source=source;this.id=id;this.revision=revision;this.name=name;this.mime=mime;
            this.size=size;
            this.sha=sha.clone();
            this.chunks=Collections.unmodifiableList(new ArrayList<>(chunks));
            // Bind metadata and authenticated byte locations independently from the
            // stable row identity. Fields are bounded and cannot contain NUL.
            MessageDigest fingerprint=sha();
            fingerprint.update(text("entry-v2\u0000"+source+"\u0000"+id+"\u0000"+revision+"\u0000"+
                name+"\u0000"+mime+"\u0000"+path+"\u0000"+modified+"\u0000"+size+"\u0000"));
            fingerprint.update(sha);
            for(String chunk:this.chunks)fingerprint.update(text(chunk));
            this.representation=hex(fingerprint.digest());
        }
        boolean sameVersion(Entry b){
            return this==b||b!=null&&size==b.size&&modified==b.modified
                &&id.equals(b.id)&&source.equals(b.source)&&revision.equals(b.revision)
                &&name.equals(b.name)&&path.equals(b.path)&&mime.equals(b.mime)
                &&MessageDigest.isEqual(sha,b.sha)&&chunks.equals(b.chunks);
        }
    }
    static final class Pending {
        final String key;
        private final byte[] ciphertext;
        private Pending(String key,byte[] ciphertext){this.key=key;this.ciphertext=ciphertext;}
    }
    static final class Head {
        final long sequence;
        final String object;
        final List<Entry> files;
        private final byte[] digest;
        private final String origin;
        private Head(String origin, long sequence, String object, List<Entry> files, byte[] digest) {
            this.origin=origin;
            this.sequence=sequence;
            this.object=object;
            this.files=Collections.unmodifiableList(new ArrayList<>(files));
            this.digest=digest.clone();
        }
        boolean isFrom(String vaultId,PublicKey writer)throws IOException {
            return origin.equals("space-v1/"+vaultId+"/catalog/"+fingerprint(writer)+"/");
        }
    }
    private final Store s3;
    private final String root;
    private final SecretKeySpec fileKey, manifestKey;
    private final SecureRandom rng = new SecureRandom();

    Vault(Store s3, String vaultId, byte[] seed) throws IOException {
        // A 256-bit random seed from pairing, never a four-digit PIN, S3 secret,
        // LAN discovery token or user-selected password.
        check(vaultId!=null&&vaultId.matches("[0-9a-f]{32}")&&seed.length==32,"Invalid vault key");
        root="space-v1/"+vaultId+"/";
        this.s3=Objects.requireNonNull(s3);
        byte[] salt=hash(text("Notes space cloud prototype v1"));
        byte[] prk=mac(salt,seed); // RFC 5869, extract and one 32-byte expand block.
        fileKey=derive(prk,root+"blob-aes-gcm");
        manifestKey=derive(prk,root+"manifest-aes-gcm");
        Arrays.fill(prk,(byte)0);
    }
    private static SecretKeySpec derive(byte[] prk,String label)throws IOException {
        return new SecretKeySpec(mac(prk,text(label+"\u0001")),"AES");
    }

    /** Encrypt input in independently authenticated chunks. The source must have
     * a known stable version; callers must re-check that version before publish. */
    Entry upload(PublicKey writer,String id,String name,String mime,long size,InputStream data)throws IOException {
        return upload(writer,id,name,mime,"",0,size,data);
    }
    Entry upload(PublicKey writer,String id,String name,String mime,String path,long modified,long size,InputStream data)throws IOException {
        check(id!=null&&id.matches("[A-Za-z0-9_-]{1,128}"),"Invalid file ID");
        metadata(name,mime,path,modified);
        check(size>=0&&size<=FILE_LIMIT,"File exceeds format limit");
        String source=fingerprint(writer),revision=randomHex(16);
        List<String> chunks=new ArrayList<>(count(size));
        MessageDigest sha=sha();
        for(int i=0;i<count(size);i++){
            int length=lengthAt(size,i);
            byte[] plain=new byte[length];
            try {
                readFully(data,plain);
                sha.update(plain);
                byte[] cipher=seal(fileKey,chunkAad(source,id,revision,size,i),plain);
                chunks.add(hex(putVerified(root+"blob/",cipher)));
            } finally {Arrays.fill(plain,(byte)0);}
        }
        check(data.read()==-1,"File length changed during upload");
        return new Entry(source,id,revision,name,mime,path,modified,size,sha.digest(),chunks);
    }

    /** An append-only, signed *complete* snapshot of one writer, never of the group.
     * Reserve sequence durably. Retry the exact staged ciphertext; do not generate
     * a different snapshot if a previous PUT timed out with unknown outcome. */
    Pending stage(KeyPair writer,long sequence,List<Entry> files)throws IOException {
        check(sequence>0&&files.size()<=FILES_LIMIT,"Invalid manifest bounds");
        String source=fingerprint(writer.getPublic());
        String prefix=manifestPrefix(source);
        byte[] encoded=encode(source,sequence,files);
        byte[] signature=sign(writer.getPrivate(),encoded);
        check(verifies(writer.getPublic(),encoded,signature),"Signing key mismatch");
        ByteArrayOutputStream bytes=new ByteArrayOutputStream();
        try(DataOutputStream out=new DataOutputStream(bytes)){
            out.writeShort(signature.length);
            out.write(signature);
            out.write(encoded);
        }
        byte[] protectedRecord=seal(manifestKey,manifestAad(source,sequence),bytes.toByteArray());
        return new Pending(prefix+format(sequence)+"-"+hex(hash(protectedRecord)),protectedRecord);
    }
    String commit(Pending staged)throws IOException {
        check(staged.key.startsWith(root+"catalog/"),"Foreign staged manifest");
        s3.put(staged.key,staged.ciphertext);
        getVerified(staged.key,staged.ciphertext.length,staged.key.substring(staged.key.length()-64));
        return staged.key;
    }
    private byte[] encode(String source,long sequence,List<Entry> files)throws IOException {
        ByteArrayOutputStream bytes=new ByteArrayOutputStream();
        try(DataOutputStream out=new DataOutputStream(new FilterOutputStream(bytes){
            public void write(int val)throws IOException{
                check(bytes.size()<MANIFEST_LIMIT,"Manifest too large");bytes.write(val);
            }
            public void write(byte[] b,int at,int len)throws IOException{
                check(len<=MANIFEST_LIMIT-bytes.size(),"Manifest too large");bytes.write(b,at,len);
            }
        })){
            out.writeUTF(root);out.writeUTF(source);out.writeLong(sequence);out.writeInt(CATALOG_V2);out.writeInt(files.size());
            Set<String> seen=new HashSet<>();
            for(Entry f:files){
                check(source.equals(f.source)&&seen.add(f.id),"Wrong owner or duplicate file ID");
                out.writeUTF(f.id);out.writeUTF(f.revision);out.writeUTF(f.name);out.writeUTF(f.mime);
                out.writeUTF(f.path);out.writeLong(f.modified);out.writeLong(f.size);out.write(f.sha);
                for(String h:f.chunks)out.write(unhex(h));
            }
        }
        return bytes.toByteArray();
    }
    Head readHead(PublicKey trusted,String key)throws IOException {
        String source=fingerprint(trusted),prefix=manifestPrefix(source);
        check(key.startsWith(prefix),"Unexpected writer namespace");
        String leaf=key.substring(prefix.length());
        check(leaf.matches("[0-9]{19}-[0-9a-f]{64}"),"Invalid manifest key");
        final long sequence;
        try {sequence=Long.parseLong(leaf.substring(0,19));}
        catch(NumberFormatException e){throw new IOException("Invalid sequence",e);}
        check(sequence>0,"Invalid sequence");
        byte[] cipher=getVerified(key,MANIFEST_LIMIT+128+TAG+NONCE,leaf.substring(20));
        byte[] record=open(manifestKey,manifestAad(source,sequence),cipher);
        try(DataInputStream outer=new DataInputStream(new ByteArrayInputStream(record))){
            int n=outer.readUnsignedShort();
            check(n>=8&&n<=128&&n<outer.available(),"Invalid signature length");
            byte[] signature=new byte[n];outer.readFully(signature);
            byte[] plain=new byte[outer.available()];outer.readFully(plain);
            check(plain.length<=MANIFEST_LIMIT&&verifies(trusted,plain,signature),"Invalid writer signature");
            try(DataInputStream in=new DataInputStream(new ByteArrayInputStream(plain))){
                check(in.readUTF().equals(root)&&in.readUTF().equals(source)&&in.readLong()==sequence,"Invalid header");
                int header=in.readInt();
                boolean v2=header==CATALOG_V2;
                int entries=v2?in.readInt():header; // Old, research-only fixtures lack dates and directories.
                check(entries>=0&&entries<=FILES_LIMIT,"Invalid manifest count");
                Set<String> seen=new HashSet<>();
                List<Entry> files=new ArrayList<>(entries);
                for(int i=0;i<entries;i++){
                    String id=in.readUTF(),revision=in.readUTF(),name=in.readUTF(),mime=in.readUTF();
                    check(id.matches("[A-Za-z0-9_-]{1,128}")&&seen.add(id)&&revision.matches("[0-9a-f]{32}"),"Invalid identity");
                    String path=v2?in.readUTF():"";
                    long modified=v2?in.readLong():0;
                    metadata(name,mime,path,modified);
                    long size=in.readLong();
                    check(size>=0&&size<=FILE_LIMIT,"Invalid asset length");
                    byte[] sha=new byte[32];in.readFully(sha);
                    int chunks=count(size);
                    check(chunks<=in.available()/32,"Incomplete chunk table");
                    List<String> keys=new ArrayList<>(chunks);
                    byte[] hash=new byte[32];
                    for(int j=0;j<chunks;j++){in.readFully(hash);keys.add(hex(hash));}
                    files.add(new Entry(source,id,revision,name,mime,path,modified,size,sha,keys));
                }
                check(in.read()==-1,"Trailing manifest bytes");
                return new Head(prefix,sequence,key,files,hash(plain));
            }
        }
    }

    /** Eventually consistent LIST is not evidence that a known snapshot vanished.
     * Caller supplies its previously verified Head (plus durable checkpoint in app). */
    Head latest(PublicKey trusted,Head previous)throws IOException {
        String prefix=manifestPrefix(fingerprint(trusted));
        check(previous==null||prefix.equals(previous.origin),"Foreign checkpoint");
        List<String> entries=s3.list(prefix,HISTORY_LIMIT);
        check(entries.size()<=HISTORY_LIMIT,"Manifest history too long");
        TreeSet<String> keys=new TreeSet<>(Comparator.reverseOrder());
        for(String name:entries)if(name.startsWith(prefix)&&name.substring(prefix.length()).matches("[0-9]{19}-[0-9a-f]{64}"))
            keys.add(name);
        Head best=previous;
        for(String key:keys){
            if(best!=null&&key.substring(prefix.length(),prefix.length()+19).compareTo(format(best.sequence))<0)break;
            if(best!=null&&best.object.equals(key))continue;
            Head next=readHead(trusted,key);
            if(best!=null&&next.sequence==best.sequence){
                check(MessageDigest.isEqual(best.digest,next.digest),"Conflicting snapshots from the same writer");
            }else best=next;
        }
        return best;
    }
    private String manifestPrefix(String source){return root+"catalog/"+source+"/";}

    /** One request of <=1 MiB needs at most two independently authenticated blobs,
     * even if it straddles the boundary. Authenticate before exposing any bytes. */
    byte[] range(Entry f,long start,int wanted)throws IOException {
        check(start>=0&&start<=f.size&&wanted>=0&&wanted<=CHUNK,"Invalid range");
        int length=(int)Math.min(wanted,f.size-start);
        if(length==0)return EMPTY;
        byte[] read=new byte[length];
        for(int n=0;n<length;){
            int index=(int)((start+n)/CHUNK), offset=(int)((start+n)%CHUNK);
            byte[] chunk=chunk(f,index);
            try {
                int copy=Math.min(length-n,chunk.length-offset);
                System.arraycopy(chunk,offset,read,n,copy);n+=copy;
            } finally {Arrays.fill(chunk,(byte)0);}
        }
        return read;
    }

    /** In production, directory must be app-private (never MediaStore/shared path).
     * Return a staged file only after the signed whole-file SHA-256 verifies. */
    Path restore(Entry f,Path privateDirectory)throws IOException {
        Path tmp=Files.createTempFile(privateDirectory,"space-restore-", ".part");
        try {
            MessageDigest sha=sha();
            try(OutputStream target=Files.newOutputStream(tmp)){
                for(int i=0;i<f.chunks.size();i++){
                    byte[] chunk=chunk(f,i);
                    try {sha.update(chunk);target.write(chunk);} finally {Arrays.fill(chunk,(byte)0);}
                }
            }
            check(MessageDigest.isEqual(sha.digest(),f.sha),"Original digest mismatch");
            return tmp;
        }catch(IOException|RuntimeException e){
            try {Files.deleteIfExists(tmp);} catch(IOException cleanup){e.addSuppressed(cleanup);}
            throw e;
        }
    }
    private byte[] chunk(Entry f,int i)throws IOException {
        int length=lengthAt(f.size,i);
        String h=f.chunks.get(i);
        byte[] sealed=getVerified(root+"blob/"+h,length+TAG+NONCE,h);
        check(sealed.length==length+TAG+NONCE,"Ciphertext length mismatch");
        return open(fileKey,chunkAad(f.source,f.id,f.revision,f.size,i),sealed);
    }
    private byte[] putVerified(String prefix,byte[] encrypted)throws IOException {
        byte[] digest=hash(encrypted);
        String h=hex(digest),name=prefix+h;
        s3.put(name,encrypted);
        getVerified(name,encrypted.length,h);
        return digest;
    }
    private byte[] getVerified(String key,int max,String expected)throws IOException {
        byte[] b=s3.get(key,max);
        check(b!=null&&b.length<=max&&MessageDigest.isEqual(hash(b),unhex(expected)),"Unavailable or damaged cloud object");
        return b;
    }
    private byte[] seal(SecretKeySpec key,byte[] aad,byte[] plain)throws IOException {
        try {
            byte[] nonce=new byte[NONCE];rng.nextBytes(nonce);
            Cipher cipher=Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE,key,new GCMParameterSpec(TAG*8,nonce));cipher.updateAAD(aad);
            byte[] encrypted=cipher.doFinal(plain);
            byte[] b=Arrays.copyOf(nonce,nonce.length+encrypted.length);
            System.arraycopy(encrypted,0,b,nonce.length,encrypted.length);
            return b;
        }catch(GeneralSecurityException e){throw new IOException("Unable to encrypt local data",e);}
    }
    private static byte[] open(SecretKeySpec key,byte[] aad,byte[] b)throws IOException {
        check(b.length>=NONCE+TAG,"Short ciphertext");
        try {
            Cipher cipher=Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE,key,new GCMParameterSpec(TAG*8,b,0,NONCE));cipher.updateAAD(aad);
            return cipher.doFinal(b,NONCE,b.length-NONCE);
        }catch(GeneralSecurityException e){throw new IOException("Cloud authentication failed",e);}
    }
    private static byte[] sign(PrivateKey key,byte[] data)throws IOException {
        try {
            Signature s=Signature.getInstance("SHA256withECDSA");
            s.initSign(key);s.update(data);return s.sign();
        }catch(GeneralSecurityException e){throw new IOException("Manifest signing failed",e);}
    }
    private static boolean verifies(PublicKey key,byte[] data,byte[] sig)throws IOException {
        try {
            Signature s=Signature.getInstance("SHA256withECDSA");
            s.initVerify(key);s.update(data);return s.verify(sig);
        }catch(GeneralSecurityException e){throw new IOException("Manifest verification failed",e);}
    }
    static String fingerprint(PublicKey key)throws IOException {
        check(key instanceof java.security.interfaces.ECPublicKey,"Unexpected signer");
        byte[] encoded=key.getEncoded();
        check(encoded!=null&&encoded.length<=256,"Invalid signer key");
        return hex(hash(encoded));
    }
    private byte[] chunkAad(String source,String id,String revision,long size,int i){
        return text(root+"blob/" + source + "/" + id + "/" + revision + "/" + size + "/" + i);
    }
    private byte[] manifestAad(String source,long sequence){return text(manifestPrefix(source)+format(sequence));}
    private String randomHex(int size){byte[] b=new byte[size];rng.nextBytes(b);return hex(b);}
    private static String format(long seq){return String.format(Locale.ROOT,"%019d",seq);}
    private static int count(long size){return (int)((size+CHUNK-1)/CHUNK);}
    private static int lengthAt(long size,int index){return (int)Math.min(CHUNK,size-(long)index*CHUNK);}
    private static void readFully(InputStream in,byte[] b)throws IOException {
        for(int off=0;off<b.length;){
            int n=in.read(b,off,b.length-off);if(n<=0)throw new EOFException("Source changed during upload");off+=n;
        }
    }
    private static void metadata(String name,String mime,String path,long modified)throws IOException {
        field(name,512);field(mime,256);
        check(!name.equals(".")&&!name.equals("..")&&name.indexOf('/')<0&&name.indexOf('\\')<0,"Invalid base name");
        check(path!=null&&path.length()<=2048&&path.indexOf('\\')<0&&modified>=0,"Invalid relative path or date");
        if(path.isEmpty())return;
        field(path,2048);
        for(String part:path.split("/",-1))check(!part.isEmpty()&&!part.equals(".")&&!part.equals(".."),"Noncanonical relative path");
    }
    private static void field(String value,int max)throws IOException {
        check(value!=null&&!value.isEmpty()&&value.length()<=max&&!value.matches("(?s).*\\p{Cntrl}.*"),"Invalid metadata");
    }
    private static byte[] text(String s){return s.getBytes(StandardCharsets.UTF_8);}
    private static MessageDigest sha(){
        try{return MessageDigest.getInstance("SHA-256");}catch(NoSuchAlgorithmException e){throw new AssertionError(e);}
    }
    private static byte[] hash(byte[] b){return sha().digest(b);}
    private static byte[] mac(byte[] k,byte[] b)throws IOException {
        try {Mac m=Mac.getInstance("HmacSHA256");m.init(new SecretKeySpec(k,"HmacSHA256"));return m.doFinal(b);}
        catch(GeneralSecurityException e){throw new IOException("Key derivation failed",e);}
    }
    private static String hex(byte[] b){
        char[] chars="0123456789abcdef".toCharArray(),out=new char[b.length*2];
        for(int i=0;i<b.length;i++){out[i*2]=chars[(b[i]&255)>>4];out[i*2+1]=chars[b[i]&15];}
        return new String(out);
    }
    private static byte[] unhex(String h)throws IOException {
        check(h.length()==64,"Invalid digest length");
        byte[] b=new byte[32];
        for(int i=0;i<32;i++){
            int a=Character.digit(h.charAt(i*2),16),c=Character.digit(h.charAt(i*2+1),16);
            check(a>=0&&c>=0,"Invalid digest");b[i]=(byte)(a*16+c);
        }
        return b;
    }
    private static void check(boolean ok,String message)throws IOException{if(!ok)throw new IOException(message);}
}
