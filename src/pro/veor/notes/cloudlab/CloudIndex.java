package pro.veor.notes.cloudlab;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.util.*;
import java.util.function.BooleanSupplier;
import javax.crypto.*;
import javax.crypto.spec.*;
import static pro.veor.notes.cloudlab.PackedFiles.*;

/** Owner-authenticated immutable catalog. One full logical snapshot per source,
 * sharded into bounded encrypted pages. Provider listing never grants membership. */
public final class CloudIndex {
    static final int PAGE_MAX=512*1024, ROW_CAP=50_000, ROWS_PER_PAGE=160, MAX_PAGES=1024, MAX_HISTORY=2048;
    static final int ROOT_MAX=64*1024, SEALED=48;
    private static final String FORMAT="notes-bucket-index-v1/";
    private final String base;
    private final SecretKeySpec derivation;
    private final Store remote;
    private final Map<String,Long> confirmedDescriptors=new LinkedHashMap<String,Long>(64,.75f,true){
        @Override protected boolean removeEldestEntry(Map.Entry<String,Long> e){return size()>ROW_CAP;}
    };
    boolean uses(CloudTransport store){return remote==store;}
    public interface Store {
        byte[] get(String object,int max)throws IOException; // null for authenticated not found only
        void put(String object,byte[] encrypted)throws IOException;
        List<String> list(String prefix,int max)throws IOException;
    }
    public static final class Row {
        public final String id,name,mime,path,descriptor;
        public final long size,date;
        public Row(String id,String name,String mime,String path,String descriptor,long size,long date){
            this.id=id;this.name=name;this.mime=mime;this.path=path;this.descriptor=descriptor;this.size=size;this.date=date;
        }
    }
    public static final class Head {
        public final long sequence;
        public final String source,object;
        public final List<Row> rows;
        private final byte[] check;
        private Head(long sequence,String source,String object,List<Row> rows,byte[] check){
            this.sequence=sequence;this.source=source;this.object=object;this.rows=Collections.unmodifiableList(rows);this.check=check;
        }
    }
    public static final class Commit {
        public final String key;
        private final byte[] body;
        private Commit(String key,byte[] body){this.key=key;this.body=body;}
        public byte[] staged(){return body.clone();}
    }
    public static final class Checkpoint {
        public final long sequence;
        public final String object;
        public Checkpoint(long sequence,String object){this.sequence=sequence;this.object=object;}
    }
    public CloudIndex(String vaultId,byte[] recovery,Store remote)throws IOException {
        test(vaultId!=null&&vaultId.matches("[0-9a-f]{32}")&&recovery!=null&&recovery.length==32,"Invalid vault key");
        base="space-v1/"+vaultId+"/";this.remote=Objects.requireNonNull(remote);
        derivation=new SecretKeySpec(mac(new SecretKeySpec(hash(text(FORMAT+"extract")), "HmacSHA256"),recovery),"HmacSHA256");
    }
    static String pin(PublicKey writer)throws IOException {
        test(writer instanceof java.security.interfaces.ECPublicKey,"Unexpected signer");
        byte[] encoded=writer.getEncoded();test(encoded!=null&&encoded.length<=256,"Invalid signer key");
        return hex(hash(encoded));
    }
    private String prefix(PublicKey key)throws IOException{return base+"catalog/"+pin(key)+"/";}
    private static String sequence(long n){return String.format(Locale.ROOT,"%019d",n);}
    private static long parseSequence(String name)throws IOException{
        test(name.matches("[0-9]{19}-[0-9a-f]{64}"),"Malformed manifest key");
        try{long n=Long.parseLong(name.substring(0,19));test(n>0,"Invalid manifest counter");return n;}
        catch(NumberFormatException e){throw new IOException("Invalid manifest counter",e);}
    }

    /** Encrypt and verify a packed descriptor before referencing it. Descriptor
     * equality is scoped to the same vault; no unencrypted hash of plaintext leaks. */
    public String descriptor(PackedFiles packs,PackedFiles.FileVersion verified,BooleanSupplier live)throws IOException{
        test(verified.verifiedFor(base+"pack/"),"Unconfirmed packed asset");
        byte[] packed=packs.encode(verified);
        test(packed.length>0&&packed.length<=PackedFiles.DESCRIPTOR_MAX,"Bad descriptor");
        String ref=saveMeta("descriptor",packed,live);
        synchronized(confirmedDescriptors){confirmedDescriptors.put(ref,verified.size);}
        return ref;
    }
    private void verifyRef(Row f,BooleanSupplier live)throws IOException{
        synchronized(confirmedDescriptors){if(Objects.equals(confirmedDescriptors.get(f.descriptor),f.size))return;}
        byte[] raw=readDescriptor(f,live);
        try(DataInputStream d=new DataInputStream(new ByteArrayInputStream(raw))){
            test(d.readInt()==0x504b4431&&d.readLong()==f.size,"Descriptor is missing or belongs to a different file size");
            // Only descriptors issued by descriptor() or already verified signed
            // snapshots can be published; current job must not bless raw hash refs.
        }
        // Keep unknown/adversarial refs out of a fresh writer. A verified roster
        // checkpoint restores its own signed references before batch processing.
        throw new IOException("Descriptor not admitted by a verified upload or manifest");
    }
    // Called ONLY by the app-private authenticated writer outbox, after all
    // packs had been verified in that exact staged file transaction.
    void recoverStaged(Row row,BooleanSupplier live)throws IOException {
        guard(live);
        synchronized(confirmedDescriptors){if(Objects.equals(confirmedDescriptors.get(row.descriptor),row.size))return;}
        byte[] raw=readDescriptor(row,live);
        try{
            try(DataInputStream in=new DataInputStream(new ByteArrayInputStream(raw))){
                test(in.readInt()==0x504b4431&&in.readLong()==row.size,"Resumed descriptor has wrong revision");
            }
            synchronized(confirmedDescriptors){confirmedDescriptors.put(row.descriptor,row.size);}
        }finally{Arrays.fill(raw,(byte)0);}
    }
    public byte[] readDescriptor(Row row,BooleanSupplier live)throws IOException{
        return loadMeta("descriptor",row.descriptor,PackedFiles.DESCRIPTOR_MAX,live);
    }
    private static void writeRow(DataOutputStream out,Row f)throws IOException{
        out.writeUTF(f.id);out.writeUTF(f.name);out.writeUTF(f.mime);out.writeUTF(f.path);
        out.writeLong(f.size);out.writeLong(f.date);out.write(unhex(f.descriptor));
    }
    private static Row readRow(DataInputStream in)throws IOException{
        String id=in.readUTF(),name=in.readUTF(),mime=in.readUTF(),path=in.readUTF();
        long size=in.readLong(),date=in.readLong();
        byte[] ref=new byte[32];in.readFully(ref);
        Row row=new Row(id,name,mime,path,hex(ref),size,date);validate(row);return row;
    }
    // A shared vault key is NOT authority to claim a remote verification.
    // These local receipts also require this admitted writer's signature; the
    // slot commits to the row/page offset, scope to the exact cycle and census.
    final class Progress {
        private final CloudOutbox outbox;
        private final KeyPair device;
        private final String scope;
        Progress(CloudOutbox outbox,String source,KeyPair device,String cycle)throws IOException{
            this.outbox=outbox;this.device=device;
            this.scope=FORMAT+"writer-progress/"+base+source+"/"+pin(device.getPublic())+"/"+cycle+"/";
        }
        private byte[] statement(String slot,byte[] payload){
            return text(scope+slot+"/"+hex(hash(payload)));
        }
        private void save(String slot,byte[] payload)throws IOException{
            byte[] data=statement(slot,payload),sig=sign(device.getPrivate(),data);
            test(verify(device.getPublic(),data,sig),"Invalid progress signer");
            try(ByteArrayOutputStream raw=new ByteArrayOutputStream();DataOutputStream out=new DataOutputStream(raw)){
                out.writeShort(sig.length);out.write(sig);out.write(payload);out.flush();outbox.save(slot,raw.toByteArray());
            }
        }
        private byte[] load(String slot)throws IOException{
            byte[] record=outbox.load(slot);
            if(record==null)return null;
            try(DataInputStream in=new DataInputStream(new ByteArrayInputStream(record))){
                int n=in.readUnsignedShort();test(n>=8&&n<=128&&n<in.available(),"Bad progress signature");
                byte[] sig=new byte[n];in.readFully(sig);
                byte[] body=new byte[in.available()];in.readFully(body);
                test(verify(device.getPublic(),statement(slot,body),sig),"Untrusted writer progress");
                return body;
            }finally{Arrays.fill(record,(byte)0);}
        }
        void remember(int first,List<Row> rows)throws IOException{
            if(rows.isEmpty()||Thread.currentThread().isInterrupted())return;
            test(rows.size()<=128,"Too many progress rows");
            try(ByteArrayOutputStream raw=new ByteArrayOutputStream();DataOutputStream out=new DataOutputStream(raw)){
                out.writeInt(rows.size());
                for(Row row:rows){
                    validate(row);
                    synchronized(confirmedDescriptors){
                        test(Objects.equals(confirmedDescriptors.get(row.descriptor),row.size),"Unconfirmed progress row");
                    }
                    writeRow(out,row);
                }
                out.flush();save("checked-"+first,raw.toByteArray());
            }
        }
        boolean saved(int first)throws IOException{return outbox.has("checked-"+first);}
        // Separate receipts for GETs after publication, not the pre-PUT page
        // proofs. Re-read the pinned signed root on every job. A cache entry
        // can only serve that very root, in that position, with that digest.
        private byte[] replay(String root,String context,String digest,int pos,BooleanSupplier live)throws IOException{
            guard(live);
            String slot="replay-"+pos;
            byte[] head=hash(text(root)),old=load(slot),encrypted;
            if(old!=null&&old.length>32&&MessageDigest.isEqual(Arrays.copyOf(old,32),head)){
                encrypted=Arrays.copyOfRange(old,32,old.length);
                test(hex(hash(encrypted)).equals(digest),"Readback shard differs from signed manifest");
                return unprotect(context,encrypted,PAGE_MAX);
            }
            encrypted=confirmed(base+"meta/"+digest,PAGE_MAX+SEALED,live);
            byte[] clear=unprotect(context,encrypted,PAGE_MAX);
            byte[] receipt=Arrays.copyOf(head,32+encrypted.length);
            System.arraycopy(encrypted,0,receipt,32,encrypted.length);
            save(slot,receipt);
            return clear;
        }
        List<Row> restore(int first)throws IOException{
            byte[] data=load("checked-"+first);
            if(data==null)return null;
            try(DataInputStream in=new DataInputStream(new ByteArrayInputStream(data))){
                int count=in.readInt();test(count>0&&count<=128,"Invalid progress size");
                List<Row> rows=new ArrayList<>(count);
                for(int i=0;i<count;i++)rows.add(readRow(in));
                test(in.read()==-1,"Trailing progress data");
                synchronized(confirmedDescriptors){for(Row r:rows)confirmedDescriptors.put(r.descriptor,r.size);}
                return rows;
            }finally{Arrays.fill(data,(byte)0);}
        }
    }

    /** An authenticated local setting must provide public signing key + writer
     * identity; never advertise this signed source via untrusted protocol HELLO.
     * Each source reserves its own monotonic counter, not a bucket-global pointer. */
    public Commit stage(String source,KeyPair writer,long next,List<Row> records,BooleanSupplier live)throws IOException{
        return stage(source,writer,next,records,live,null);
    }
    Commit stage(String source,KeyPair writer,long next,List<Row> records,BooleanSupplier live,Progress progress)throws IOException{
        test(source!=null&&source.matches("[0-9a-f]{32}")&&next>0&&records.size()<=ROW_CAP,"Invalid signed manifest scope");
        List<Row> items=new ArrayList<>(records);items.sort(Comparator.comparing(a->a.id));
        List<String> pages=new ArrayList<>();
        String pageContext="page/"+pin(writer.getPublic())+"/"+source;
        String prev=null;
        List<byte[]> current=new ArrayList<>(ROWS_PER_PAGE);
        int pageBytes=4;
        for(Row f:items){
            // Pure local work. Remote probes, uploads and readbacks each keep
            // their own live guard, even when the previous row was local.
            if(current.size()%32==0)guard(live);
            validate(f);test(prev==null||prev.compareTo(f.id)<0,"Nonunique file ID");prev=f.id;
            verifyRef(f,live);
            ByteArrayOutputStream body=new ByteArrayOutputStream();
            try(DataOutputStream out=new DataOutputStream(body)){
                writeRow(out,f);
            }
            byte[] frame=body.toByteArray();test(frame.length+4<=PAGE_MAX,"Catalog row exceeds wire limit");
            if(current.size()==ROWS_PER_PAGE||pageBytes+frame.length>PAGE_MAX){
                pages.add(savePage(current,pageContext,live,progress,pages.size()));current.clear();pageBytes=4;
            }
            current.add(frame);pageBytes+=frame.length;
        }
        if(!current.isEmpty())pages.add(savePage(current,pageContext,live,progress,pages.size()));
        test(pages.size()<=MAX_PAGES,"Catalog has too many pages");
        byte[] signed;
        try(ByteArrayOutputStream raw=new ByteArrayOutputStream();DataOutputStream out=new DataOutputStream(raw)){
            out.writeInt(0x424b5431);out.writeUTF(base);out.writeUTF(source);out.writeUTF(pin(writer.getPublic()));
            out.writeLong(next);out.writeInt(items.size());out.writeInt(pages.size());
            for(String page:pages)out.write(unhex(page));out.flush();signed=raw.toByteArray();
        }
        byte[] sig=sign(writer.getPrivate(),signed);
        test(verify(writer.getPublic(),signed,sig),"Signing key mismatch");
        String context=prefix(writer.getPublic())+sequence(next);
        ByteArrayOutputStream wrapped=new ByteArrayOutputStream();
        try(DataOutputStream out=new DataOutputStream(wrapped)){out.writeShort(sig.length);out.write(sig);out.write(signed);}
        byte[] encrypted=protect("manifest/"+context,wrapped.toByteArray());
        return new Commit(context+"-"+hex(hash(encrypted)),encrypted);
    }
    private String savePage(List<byte[]> entries,String context,BooleanSupplier live,Progress progress,int pos)throws IOException{
        ByteArrayOutputStream page=new ByteArrayOutputStream();
        try(DataOutputStream out=new DataOutputStream(page)){
            out.writeInt(entries.size());for(byte[] entry:entries)out.write(entry);
        }
        if(progress==null)return saveMeta(context,page.toByteArray(),live);
        guard(live);
        byte[] encrypted=protect(context,page.toByteArray()),digest=hash(encrypted);
        String slot="page-"+pos,ref=hex(digest);
        byte[] confirmed=progress.load(slot);
        if(confirmed==null){
            admit(base+"meta/"+ref,encrypted,live); // probe, PUT when absent, then verified GET
            progress.save(slot,digest);
        }else test(MessageDigest.isEqual(confirmed,digest),"Changed progress page");
        return ref;
    }

    /** Restore exact staged commit after process death or unknown PUT outcome.
     * It must match the source/fresh verified roster before caller enables PUT. */
    public Commit resume(String source,PublicKey writer,String key,byte[] staged,BooleanSupplier live)throws IOException{
        guard(live);
        rootRecord(source,writer,key,staged); // validates signature, epoch field and scope
        return new Commit(key,staged.clone());
    }
    static long commitSequence(Commit exact)throws IOException{
        return parseSequence(exact.key.substring(exact.key.lastIndexOf('/')+1));
    }
    boolean storedRoot(Commit exact,BooleanSupplier live)throws IOException{
        guard(live);
        byte[] stored=remote.get(exact.key,ROOT_MAX);
        guard(live);
        if(stored==null)return false;
        test(MessageDigest.isEqual(stored,exact.body),"Immutable root does not match staged bytes");
        return true;
    }
    public void publish(Commit c,BooleanSupplier live)throws IOException{publish(c,live,null);}
    void publish(Commit c,BooleanSupplier live,CloudTransport.SendFence fence)throws IOException{
        guard(live);
        test(c.key.startsWith(base+"catalog/"),"Manifest scope mismatch");
        admit(c.key,c.body,live,fence);
    }

    public Head latest(String source,PublicKey writer,Checkpoint prior,BooleanSupplier live)throws IOException{
        return latest(source,writer,prior,live,null);
    }
    private Head latest(String source,PublicKey writer,Checkpoint prior,BooleanSupplier live,Progress recovery)throws IOException{
        return latest(source,writer,prior,live,recovery,null);
    }
    Head latestStaged(String source,PublicKey writer,Checkpoint prior,BooleanSupplier live,CloudOutbox checked)throws IOException{
        return latest(source,writer,prior,live,null,checked);
    }
    private Head latest(String source,PublicKey writer,Checkpoint prior,BooleanSupplier live,Progress recovery,
                        CloudOutbox checked)throws IOException{
        String prefix=prefix(writer);
        guard(live);
        if(prior!=null){
            test(prior.object.startsWith(prefix)&&parseSequence(prior.object.substring(prefix.length()))==prior.sequence,
                    "Untrusted checkpoint");
        }
        TreeSet<String> seen=new TreeSet<>(Comparator.reverseOrder());seen.addAll(remote.list(prefix,MAX_HISTORY));
        test(seen.size()<=MAX_HISTORY,"Manifest history needs retention");
        Root newest=null;
        for(String object:seen){
            guard(live);
            test(object.startsWith(prefix),"Unexpected manifest namespace");
            long seq=parseSequence(object.substring(prefix.length()));
            if(prior!=null&&seq<prior.sequence||newest!=null&&seq<newest.sequence)break;
            if(prior!=null&&object.equals(prior.object)){
                // Include same-sequence alternatives, so stale backend data cannot hide a fork.
                if(newest==null)newest=rootRecord(source,writer,object,confirmed(object,ROOT_MAX,live));
                continue;
            }
            Root candidate=rootRecord(source,writer,object,confirmed(object,ROOT_MAX,live));
            if(prior!=null&&seq==prior.sequence){
                Root pinned=rootRecord(source,writer,prior.object,confirmed(prior.object,ROOT_MAX,live));
                test(MessageDigest.isEqual(pinned.check,candidate.check),"Manifest conflict");
            }
            if(newest!=null){
                test(newest.sequence==candidate.sequence&&MessageDigest.isEqual(newest.check,candidate.check),"Manifest conflict");
            }else newest=candidate;
        }
        // LIST omission does not invalidate the last trusted version. Retry its exact
        // address; if it is unavailable callers keep the previously verified snapshot.
        if(newest==null&&prior!=null)newest=rootRecord(source,writer,prior.object,confirmed(prior.object,ROOT_MAX,live));
        if(newest==null)return null;
        List<Row> rows=new ArrayList<>(newest.rows);
        String previous=null,context="page/"+pin(writer)+"/"+source;
        int posPage=0;
        for(String page:newest.shards){
            byte[] content;
            if(checked!=null)content=readStagedPage(checked,posPage,context,page,live);
            // A cold writer may run out of admission time while reading even
            // one slow page. Resume only a local, signer-bound receipt for the
            // already pinned root; confirming a new single-page root still reads it.
            else if(recovery!=null&&(newest.shards.size()!=1||prior!=null&&newest.object.equals(prior.object)))
                content=recovery.replay(newest.object,context,page,posPage,live);
            else content=loadMeta(context,page,PAGE_MAX,live);
            posPage++;
            try(DataInputStream in=new DataInputStream(new ByteArrayInputStream(content))){
                int count=in.readInt();
                test(count>0&&count<=ROWS_PER_PAGE&&rows.size()+count<=newest.rows,"Invalid page entries");
                for(int pos=0;pos<count;pos++){
                    Row f=readRow(in);
                    test(previous==null||previous.compareTo(f.id)<0,"Duplicate/unsorted source ID");rows.add(f);previous=f.id;
                }
                test(in.read()==-1,"Trailing page data");
            }
        }
        test(rows.size()==newest.rows,"Incomplete snapshot");
        guard(live);
        return new Head(newest.sequence,source,newest.object,rows,newest.check);
    }

    private byte[] readStagedPage(CloudOutbox checked,int pos,String context,String digest,BooleanSupplier live)throws IOException{
        guard(live);
        String slot="replay-"+pos;
        byte[] ciphertext=checked.load(slot);
        // No local receipt grants authenticity. Match the bytes to the
        // hash in the author's freshly verified remote root, then verify AEAD.
        if(ciphertext!=null&&ciphertext.length<=PAGE_MAX+SEALED&&digest.equals(hex(hash(ciphertext))))
            return unprotect(context,ciphertext,PAGE_MAX);
        ciphertext=confirmed(base+"meta/"+digest,PAGE_MAX+SEALED,live);
        byte[] page=unprotect(context,ciphertext,PAGE_MAX);
        checked.save(slot,ciphertext);
        return page;
    }

    /** Re-admit references only on the writer's proven private namespace. The
     * verified end-to-end catalog state can skip resending unchanged originals. */
    public Head recoverOwn(String source,KeyPair local,Checkpoint prior,BooleanSupplier live)throws IOException{
        return recoverOwn(source,local,prior,live,null);
    }
    Head recoverOwn(String source,KeyPair local,Checkpoint prior,BooleanSupplier live,Progress recovery)throws IOException{
        byte[] nonce=new byte[32];new SecureRandom().nextBytes(nonce);
        test(verify(local.getPublic(),nonce,sign(local.getPrivate(),nonce)),"Writer does not own signing key");
        Head exact=latest(source,local.getPublic(),prior,live,recovery);
        guard(live);
        if(exact!=null)synchronized(confirmedDescriptors){
            for(Row r:exact.rows)confirmedDescriptors.put(r.descriptor,r.size);
        }
        return exact;
    }

    private static final class Root {
        final long sequence;
        final String object;
        final int rows;
        final List<String> shards;
        final byte[] check;
        Root(long sequence,String object,int rows,List<String> shards,byte[] check){
            this.sequence=sequence;this.object=object;this.rows=rows;this.shards=shards;this.check=check;
        }
    }
    private Root rootRecord(String source,PublicKey writer,String object,byte[] encrypted)throws IOException{
        String prefix=prefix(writer);
        test(object.startsWith(prefix),"Wrong writer");
        String leaf=object.substring(prefix.length());long sequence=parseSequence(leaf);
        test(leaf.substring(20).equals(hex(hash(encrypted))),"Manifest object hash mismatch");
        byte[] plain=unprotect("manifest/"+prefix+sequence(sequence),encrypted,ROOT_MAX);
        try(DataInputStream body=new DataInputStream(new ByteArrayInputStream(plain))){
            int n=body.readUnsignedShort();test(n>=8&&n<=128&&n<body.available(),"Bad manifest signature");
            byte[] sig=new byte[n];body.readFully(sig);
            byte[] signed=new byte[body.available()];body.readFully(signed);
            test(verify(writer,signed,sig),"Manifest not signed by pinned writer");
            try(DataInputStream in=new DataInputStream(new ByteArrayInputStream(signed))){
                test(in.readInt()==0x424b5431&&in.readUTF().equals(base)&&in.readUTF().equals(source)
                     &&in.readUTF().equals(pin(writer))&&in.readLong()==sequence,"Signed manifest scope mismatch");
                int rows=in.readInt(),count=in.readInt();
                test(rows>=0&&rows<=ROW_CAP&&count>=0&&count<=MAX_PAGES&&(rows==0?count==0:count>0&&count<=rows)
                     &&in.available()==count*32,
                     "Bad manifest tail");
                List<String> pages=new ArrayList<>(count);Set<String> unique=new HashSet<>();
                for(int p=0;p<count;p++){byte[] hash=new byte[32];in.readFully(hash);String ref=hex(hash);
                    test(unique.add(ref),"Duplicate manifest page");pages.add(ref);}
                return new Root(sequence,object,rows,pages,hash(signed));
            }
        }
    }

    private String saveMeta(String context, byte[] clear,BooleanSupplier live)throws IOException{
        guard(live);byte[] encrypted=protect(context,clear);String h=hex(hash(encrypted));
        admit(base+"meta/"+h,encrypted,live);return h;
    }
    private byte[] loadMeta(String context,String digest,int cap,BooleanSupplier live)throws IOException{
        unhex(digest);return unprotect(context,confirmed(base+"meta/"+digest,cap+SEALED,live),cap);
    }
    static final class Missing extends IOException {
        Missing(){super("Object not verified");}
    }
    private byte[] confirmed(String object,int max,BooleanSupplier live)throws IOException{
        guard(live);byte[] data=remote.get(object,max);
        if(data==null){guard(live);throw new Missing();} // scoped 404 only
        test(data.length<=max&&object.endsWith(hex(hash(data))),"Object not verified");
        if(remote instanceof CloudTransport)((CloudTransport)remote).requireActive();
        else guard(live);
        return data;
    }
    private void admit(String key,byte[] encrypted,BooleanSupplier live)throws IOException{admit(key,encrypted,live,null);}
    private void admit(String key,byte[] encrypted,BooleanSupplier live,CloudTransport.SendFence fence)throws IOException{
        if(remote instanceof CloudTransport)((CloudTransport)remote).admit(key,encrypted,live,fence);
        else ImmutablePut.admit(key,encrypted,remote::get,(object,body)->{
            guard(live);
            if(fence!=null){
                try{fence.beforeSend();guard(live);}
                catch(IOException notSent){
                    try{fence.unsent();}catch(IOException durable){notSent.addSuppressed(durable);}
                    throw notSent;
                }
            }
            remote.put(object,body);
        },live);
    }
    private byte[] protect(String context,byte[] clear)throws IOException{
        // Opaque token uses a distinct MAC purpose. Subkey + zero nonce is
        // safe only because context and exact plaintext determine the subkey.
        byte[] commitment=mac(derivation,text(FORMAT+base+"commit/"+context),hash(clear));
        byte[] body=aead(Cipher.ENCRYPT_MODE,context,commitment,clear);
        byte[] result=Arrays.copyOf(commitment,commitment.length+body.length);
        System.arraycopy(body,0,result,commitment.length,body.length);return result;
    }
    private byte[] unprotect(String context,byte[] in,int cap)throws IOException{
        test(in.length>=SEALED&&in.length-SEALED<=cap,"Encrypted metadata out of bounds");
        byte[] commitment=Arrays.copyOf(in,32);
        byte[] clear=aead(Cipher.DECRYPT_MODE,context,commitment,Arrays.copyOfRange(in,32,in.length));
        test(MessageDigest.isEqual(commitment,mac(derivation,text(FORMAT+base+"commit/"+context),hash(clear))),
             "Metadata commitment mismatch");
        return clear;
    }
    private byte[] aead(int mode,String context,byte[] commitment,byte[] bytes)throws IOException{
        try{
            byte[] key=mac(derivation,text(FORMAT+base+"key/"+context),commitment);
            try{
                Cipher c=Cipher.getInstance("AES/GCM/NoPadding");
                c.init(mode,new SecretKeySpec(key,"AES"),new GCMParameterSpec(128,new byte[12]));
                c.updateAAD(text(FORMAT+base+"aad/"+context));c.updateAAD(commitment);return c.doFinal(bytes);
            }finally{Arrays.fill(key,(byte)0);}
        }catch(GeneralSecurityException damage){throw new IOException("Encrypted metadata authentication failed",damage);}
    }
    private static byte[] mac(SecretKeySpec key,byte[]... operands)throws IOException{
        try{Mac m=Mac.getInstance("HmacSHA256");m.init(key);for(byte[] part:operands)m.update(part);return m.doFinal();}
        catch(GeneralSecurityException ex){throw new IOException("Metadata key failed",ex);}
    }
    private static byte[] sign(PrivateKey key,byte[] data)throws IOException{
        try{Signature s=Signature.getInstance("SHA256withECDSA");s.initSign(key);s.update(data);return s.sign();}
        catch(GeneralSecurityException ex){throw new IOException("Manifest signing failed",ex);}
    }
    private static boolean verify(PublicKey key,byte[] data,byte[] sig)throws IOException{
        try{Signature s=Signature.getInstance("SHA256withECDSA");s.initVerify(key);s.update(data);return s.verify(sig);}
        catch(GeneralSecurityException ex){throw new IOException("Manifest verification failed",ex);}
    }
    private static void validate(Row f)throws IOException{
        test(f.id!=null&&f.id.matches("[A-Za-z0-9_-]{1,128}")&&valid(f.name,512,false)&&valid(f.mime,256,false)&&
             valid(f.path,2048,true)&&f.name.indexOf('/')<0&&f.name.indexOf('\\')<0&&f.path.indexOf('\\')<0&&
             !f.name.equals(".")&&!f.name.equals("..")&&f.date>=0&&f.size>=0&&f.size<=FILE_MAX,"Invalid signed file metadata");
        if(!f.path.isEmpty())for(String part:f.path.split("/",-1))test(!part.isEmpty()&&!part.equals(".")&&!part.equals(".."),"Invalid relative folder");
        unhex(f.descriptor);
    }
    private static boolean valid(String s,int max,boolean empty){
        return s!=null&&s.length()<=max&&(empty||!s.isEmpty())&&!s.matches("(?s).*\\p{Cntrl}.*");
    }
    static void guard(BooleanSupplier live)throws InterruptedIOException{
        if(Thread.currentThread().isInterrupted()||!live.getAsBoolean())throw new InterruptedIOException("Cloud paused");
    }
}
