package pro.veor.notes.cloudlab;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.*;
import java.security.spec.ECGenParameterSpec;
import java.util.*;
import static java.util.Collections.*;

final class VaultTest {
    private static final String ID="89abc0123456789deada123456789dad";
    /** Test fixtures exercise an S3-like store on a local disk, not a mock of crypto. */
    private static final class LocalS3 implements Vault.Store {
        final Path disk;
        final List<String> reads=new ArrayList<>();
        boolean staleList, failAfterWrite;
        LocalS3(Path disk){this.disk=disk;}
        Path path(String key){
            if(!key.matches("[a-z0-9/-]+")||key.startsWith("/"))throw new IllegalArgumentException(key);
            return disk.resolve(key);
        }
        public void put(String key,byte[] data)throws IOException {
            Path object=path(key);Files.createDirectories(object.getParent());
            if(Files.exists(object)){eq(Files.readAllBytes(object),data,"immutable retry");}
            else {
                Path staged=Files.createTempFile(object.getParent(),"new-", ".tmp");
                Files.write(staged,data);Files.move(staged,object,StandardCopyOption.ATOMIC_MOVE);
            }
            if(failAfterWrite){failAfterWrite=false;throw new IOException("Synthetic lost PUT success response");}
        }
        public byte[] get(String key,int max)throws IOException {
            reads.add(key);
            Path file=path(key);
            if(Files.size(file)>max)throw new IOException("Oversized object");
            return Files.readAllBytes(file);
        }
        public List<String> list(String prefix,int maxKeys)throws IOException {
            if(staleList||!Files.isDirectory(path(prefix)))return emptyList();
            List<String> keys=new ArrayList<>();
            try(DirectoryStream<Path> entries=Files.newDirectoryStream(path(prefix))){
                for(Path f:entries){
                    if(!Files.isRegularFile(f)||keys.size()>=maxKeys)throw new IOException("Too many keys");
                    keys.add(disk.relativize(f).toString());
                }
            }
            return keys;
        }
    }

    private static void test(Path tmp)throws Exception {
        LocalS3 store=new LocalS3(tmp.resolve("s3"));
        Path staging=Files.createDirectory(tmp.resolve("private-consumer"));
        byte[] seed=new byte[32];new SecureRandom().nextBytes(seed);
        KeyPairGenerator key=KeyPairGenerator.getInstance("EC");
        key.initialize(new ECGenParameterSpec("secp256r1"));
        KeyPair phone=key.generateKeyPair(),tablet=key.generateKeyPair();
        byte[] phonePhoto=new byte[3*Vault.CHUNK+451],tabletPdf=new byte[36548],empty=new byte[0];
        new Random(73).nextBytes(phonePhoto);new Random(82).nextBytes(tabletPdf);
        byte[] privateMarker="Never-visible-to-provider-558267".getBytes(StandardCharsets.UTF_8);
        System.arraycopy(privateMarker,0,phonePhoto,0,privateMarker.length);

        // Independent source writers (could use equal local IDs). A fresh reader need not see
        // either device online and has no access to the private signing keys.
        Vault p=new Vault(store,ID,seed),t=new Vault(store,ID,seed);
        Vault.Entry photo=p.upload(phone.getPublic(),"row12","Private name JPEG.jpg","image/jpeg",phonePhoto.length,new ByteArrayInputStream(phonePhoto));
        Vault.Entry pdf=t.upload(tablet.getPublic(),"row12","Private name PDF.pdf","application/pdf",tabletPdf.length,new ByteArrayInputStream(tabletPdf));
        Vault.Entry zero=t.upload(tablet.getPublic(),"z","empty.pdf","application/pdf",0,new ByteArrayInputStream(empty));
        Vault.Pending maybeDelivered=p.stage(phone,3,singletonList(photo));
        store.failAfterWrite=true;
        denied(()->p.commit(maybeDelivered),"lost PUT success");
        String phoneHead=p.commit(maybeDelivered);
        t.commit(t.stage(tablet,2,Arrays.asList(pdf,zero)));
        Vault read=new Vault(store,ID,seed);
        Vault.Head a=read.latest(phone.getPublic(),null),b=read.latest(tablet.getPublic(),null);
        check(a.sequence==3&&b.sequence==2&&a.files.size()==1&&b.files.size()==2,"initial manifests");
        check(a.files.get(0).id.equals(b.files.get(0).id)&&!a.files.get(0).source.equals(b.files.get(0).source),"separate writers");
        Path exact=read.restore(a.files.get(0),staging);
        eq(Files.readAllBytes(exact),phonePhoto,"restore full photo");
        Files.delete(exact);
        Path second=read.restore(b.files.get(0),staging);
        eq(Files.readAllBytes(second),tabletPdf,"restore independent publisher");
        Files.delete(second);
        Path zerofile=read.restore(b.files.get(1),staging);
        check(Files.size(zerofile)==0,"empty verified SHA");Files.delete(zerofile);
        System.out.println("PASS disjoint source manifests, source offline, byte-exact restores, empty original, interrupted PUT retry");

        store.reads.clear();
        eq(read.range(photo,1000,64),Arrays.copyOfRange(phonePhoto,1000,1064),"first range");
        check(store.reads.size()==1,"single media read");
        store.reads.clear();
        eq(read.range(photo,Vault.CHUNK-5,25),Arrays.copyOfRange(phonePhoto,Vault.CHUNK-5,Vault.CHUNK+20),"cross-block seek");
        check(store.reads.size()==2,"bounded media seek");
        store.reads.clear();
        eq(read.range(photo,photo.size-17,1024),Arrays.copyOfRange(phonePhoto,phonePhoto.length-17,phonePhoto.length),"tail clipping");
        check(store.reads.size()==1,"tail read");
        String damaged=store.reads.get(0);
        byte[] last=Files.readAllBytes(store.path(damaged)),corrupt=last.clone();
        corrupt[corrupt.length-1]^=1;Files.write(store.path(damaged),corrupt);
        denied(()->read.range(photo,photo.size-17,17),"damaged chunk");
        denied(()->read.restore(photo,staging),"damaged restore");
        try(DirectoryStream<Path> children=Files.newDirectoryStream(staging)){
            check(!children.iterator().hasNext(),"partial output cleanup");
        }
        Files.write(store.path(damaged),last);
        denied(()->read.range(photo,-1,50),"negative offset");
        denied(()->read.range(photo,0,Vault.CHUNK+1),"large request");
        denied(()->p.upload(phone.getPublic(),"broken","broken.bin","x/a",2,new ByteArrayInputStream(new byte[1])),"partial original");
        denied(()->p.upload(phone.getPublic(),"broken","broken.bin","x/a",1,new ByteArrayInputStream(new byte[2])),"grown original");
        System.out.println("PASS 1–2 authenticated block seeks, EOF, corruption rejected, no partial export");

        // Same known manifests after a stale provider response, and no unsigned or
        // cross-source replacement even for a party with access to the bucket.
        store.staleList=true;
        check(read.latest(phone.getPublic(),a)==a,"stale empty listing must not clear known files");
        store.staleList=false;
        denied(()->read.readHead(tablet.getPublic(),phoneHead),"wrong signer");
        denied(()->read.latest(tablet.getPublic(),a),"wrong checkpoint");
        byte[] wrong=seed.clone();wrong[0]^=1;
        denied(()->new Vault(store,ID,wrong).readHead(phone.getPublic(),phoneHead),"wrong group key");
        denied(()->p.stage(tablet,4,singletonList(photo)),"cannot publish another writer's entry");
        String forged=forgeWithGroupKey(store,seed,phoneHead,tablet.getPrivate());
        try{
            read.readHead(phone.getPublic(),forged);
            throw new AssertionError("group secret does not let another writer forge a manifest");
        }catch(IOException rejected){check("Invalid writer signature".equals(rejected.getMessage()),"must verify AEAD before rejection");}
        Files.delete(store.path(forged));
        byte[] encryptedManifest=Files.readAllBytes(store.path(phoneHead));
        byte[] broken=encryptedManifest.clone();broken[broken.length/2]^=127;
        Files.write(store.path(phoneHead),broken);
        denied(()->read.readHead(phone.getPublic(),phoneHead),"tampered manifest");
        Files.write(store.path(phoneHead),encryptedManifest);
        p.commit(p.stage(phone,4,singletonList(photo)));
        Vault.Head c=read.latest(phone.getPublic(),a);
        check(c.sequence==4,"accept complete newer snapshot");
        // A provider can hide revision 4, but the client keeps its verified checkpoint.
        Path current=store.path(c.object),moved=tmp.resolve("provider-withheld-head");
        Files.move(current,moved);
        check(read.latest(phone.getPublic(),c)==c,"stale signed revision cannot roll back");
        Files.move(moved,current);
        p.commit(p.stage(phone,4,emptyList()));
        denied(()->read.latest(phone.getPublic(),c),"conflicting snapshots");
        System.out.println("PASS history monotonicity and fork detection, malformed/tampered/foreign snapshots rejected");

        try(java.util.stream.Stream<Path> stream=Files.walk(store.disk)){
            for(Path object:(Iterable<Path>)stream.filter(Files::isRegularFile)::iterator){
                String cipher=new String(Files.readAllBytes(object),StandardCharsets.ISO_8859_1);
                check(!cipher.contains("Private name")&&!cipher.contains(new String(privateMarker,StandardCharsets.UTF_8)),"no plaintext data or metadata");
                check(!object.toString().contains("Private name"),"no plaintext name in keys");
            }
        }
        System.out.println("PASS only opaque ciphertext persisted (metadata and content encrypted)");
    }

    /** A paired reader knows the group key but lacks the source's signing key.
     * Build an AEAD-valid forged envelope with the wrong per-device signature. */
    private static String forgeWithGroupKey(LocalS3 store,byte[] seed,String real,PrivateKey imposter)throws Exception{
        String root="space-v1/"+ID+"/",base=real.substring(0,real.lastIndexOf('/')+1);
        String owner=base.substring(root.length()+8,base.length()-1);
        long seq=99;
        String numbered=base+String.format(Locale.ROOT,"%019d",seq);
        ByteArrayOutputStream body=new ByteArrayOutputStream();
        try(DataOutputStream out=new DataOutputStream(body)){
            out.writeUTF(root);out.writeUTF(owner);out.writeLong(seq);out.writeInt(0);
        }
        Signature wrong=Signature.getInstance("SHA256withECDSA");
        wrong.initSign(imposter);wrong.update(body.toByteArray());
        byte[] sig=wrong.sign();
        ByteArrayOutputStream plain=new ByteArrayOutputStream();
        try(DataOutputStream out=new DataOutputStream(plain)){
            out.writeShort(sig.length);out.write(sig);out.write(body.toByteArray());
        }
        MessageDigest sha=MessageDigest.getInstance("SHA-256");
        javax.crypto.Mac mac=javax.crypto.Mac.getInstance("HmacSHA256");
        byte[] salt=sha.digest("Notes space cloud prototype v1".getBytes(StandardCharsets.UTF_8));
        mac.init(new javax.crypto.spec.SecretKeySpec(salt,"HmacSHA256"));byte[] prk=mac.doFinal(seed);
        mac.init(new javax.crypto.spec.SecretKeySpec(prk,"HmacSHA256"));
        byte[] key=mac.doFinal((root+"manifest-aes-gcm\u0001").getBytes(StandardCharsets.UTF_8));
        byte[] iv=new byte[12];new SecureRandom().nextBytes(iv);
        javax.crypto.Cipher cipher=javax.crypto.Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(javax.crypto.Cipher.ENCRYPT_MODE,new javax.crypto.spec.SecretKeySpec(key,"AES"),
                    new javax.crypto.spec.GCMParameterSpec(128,iv));
        cipher.updateAAD(numbered.getBytes(StandardCharsets.UTF_8));
        ByteArrayOutputStream encrypted=new ByteArrayOutputStream();
        encrypted.write(iv);encrypted.write(cipher.doFinal(plain.toByteArray()));byte[] blob=encrypted.toByteArray();
        StringBuilder suffix=new StringBuilder(64);
        for(byte b:sha.digest(blob))suffix.append(String.format(Locale.ROOT,"%02x",b&255));
        String object=numbered+"-"+suffix;store.put(object,blob);return object;
    }

    private static void adapter(Path tmp)throws Exception{
        LocalS3 disk=new LocalS3(tmp.resolve("adapter-s3"));
        final int[] gets={0};
        final boolean[] readAll={false},crossWriter={false},cycle={false},closed={false};
        S3Store.Api api=new S3Store.Api(){
            public void putObject(String bucket,String key,byte[] data)throws IOException {
                check(bucket.equals("person-at-example.com"),"path-style bucket");
                disk.put(key,data);
            }
            public InputStream getObject(String bucket,String key)throws IOException {
                gets[0]++;
                if(readAll[0])return new InputStream(){
                    public int read(){return 'x';}
                    public int read(byte[] b,int at,int len){return len;}
                    public void close(){closed[0]=true;}
                };
                return Files.newInputStream(disk.path(key));
            }
            public S3Store.Page listObjectsV2(String bucket,String prefix,String token,int pageSize)throws IOException{
                if(cycle[0])return new S3Store.Page(emptyList(),true,"reused");
                if(crossWriter[0])return new S3Store.Page(singletonList("unrelated-key"),false,null);
                List<String> k=disk.list(prefix,20);
                Collections.sort(k);
                if(k.size()>1&&token==null)return new S3Store.Page(singletonList(k.get(0)),true,"page-2");
                return new S3Store.Page(k.isEmpty()?k:singletonList(k.get(k.size()-1)),false,null);
            }
        };
        S3Store adapter=new S3Store(api,"person-at-example.com",ID);
        KeyPairGenerator key=KeyPairGenerator.getInstance("EC");
        key.initialize(new ECGenParameterSpec("secp256r1"));
        KeyPair who=key.generateKeyPair();
        byte[] secret=new byte[32];new SecureRandom().nextBytes(secret);
        Vault v=new Vault(adapter,ID,secret);
        byte[] data=new byte[5*Vault.CHUNK];
        new Random(121).nextBytes(data);
        Vault.Entry f=v.upload(who.getPublic(),"media","sample.mp4","video/mp4",data.length,new ByteArrayInputStream(data));
        v.commit(v.stage(who,1,emptyList()));
        String latest=v.commit(v.stage(who,2,singletonList(f)));
        Vault.Head head=v.latest(who.getPublic(),null);
        check(head.sequence==2&&head.files.size()==1,"S3 v2 paginated contract");
        gets[0]=0;
        eq(Arrays.copyOfRange(data,4*Vault.CHUNK-8,4*Vault.CHUNK+8),v.range(head.files.get(0),4*Vault.CHUNK-8,16),"late seek");
        check(gets[0]==2,"did not read preceding object data before seeking");
        denied(()->adapter.put(latest,new byte[100]),"incorrect digest key");
        denied(()->adapter.get("another-app/private",128),"vault scope");
        readAll[0]=true;
        denied(()->adapter.get(latest,128),"unbounded provider object");
        check(closed[0],"stream closed");
        readAll[0]=false;
        crossWriter[0]=true;
        denied(()->v.latest(who.getPublic(),head),"out-of-prefix LIST");
        crossWriter[0]=false;cycle[0]=true;
        denied(()->v.latest(who.getPublic(),head),"pagination cycle");
        System.out.println("PASS API contract: path-style bucket, verified immutable PUT, bounded GET, LIST v2 pagination and malformed response rejection");
    }

    private static void estimate100GB(){
        long size=0,objects=0,encrypted=0,digests=0,blocks=0;
        // Realistic logical mix; no 100 GB files or I/O. 970 videos plus 3,000 images.
        for(int i=0;i<3970;i++){
            long n=i<970?100_000_000:1_000_000;
            size+=n;encrypted+=PackPlan.bytes(n);objects+=PackPlan.packs(n);
            blocks+=PackPlan.blocks(n);digests+=PackPlan.digestBytes(n);
        }
        check(size==100_000_000_000L&&blocks==96120&&objects==5910,"logical packed scale");
        check(encrypted==size+28L*blocks&&digests>Vault.MANIFEST_LIMIT,"separate descriptor tables necessary");
        List<Integer> shards=PackPlan.catalogShards(3970);
        check(shards.size()==3&&Collections.max(shards)<=PackPlan.SHARD_LIMIT,"catalog shards capped");
        long largest=Vault.FILE_LIMIT;
        check(PackPlan.packs(largest)==256&&PackPlan.digestBytes(largest)==270336,"largest file descriptor");
        PackPlan.Span before=PackPlan.span(32L*Vault.CHUNK+413,31);
        PackPlan.Span after=PackPlan.span(32L*Vault.CHUNK+413,32);
        check(before.pack==0&&before.last==32L*PackPlan.ENCODED_BLOCK-1,"end of first pack");
        check(after.pack==1&&after.first==0&&after.last==413+28-1,"range in next pack, short tail");
        System.out.println("PASS sizing only: 100 GB, "+blocks+" blocks, "+objects+
            " packed objects, "+shards.size()+" bounded catalog shards (not implementation or cloud benchmark)");
    }

    private interface Checked{void run()throws Exception;}
    private static void denied(Checked work,String message)throws Exception{
        try{work.run();}catch(IOException expected){return;}throw new AssertionError(message);
    }
    private static void eq(byte[] a,byte[] b,String message){check(Arrays.equals(a,b),message);}
    private static void check(boolean yes,String message){if(!yes)throw new AssertionError(message);}
    public static void main(String[] args)throws Exception{
        Path root=Files.createTempDirectory("notes-cloud-lab-");
        try{test(root);adapter(root);estimate100GB();}finally {
            try(java.util.stream.Stream<Path> walk=Files.walk(root)){
                for(Iterator<Path> i=walk.sorted(Comparator.reverseOrder()).iterator();i.hasNext();)Files.delete(i.next());
            }
        }
    }
}
