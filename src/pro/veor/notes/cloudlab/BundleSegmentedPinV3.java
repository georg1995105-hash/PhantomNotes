package pro.veor.notes.cloudlab;

import java.io.*;
import java.nio.channels.FileChannel;
import java.nio.file.*;
import java.security.*;
import java.util.*;
import java.util.function.BooleanSupplier;
import javax.crypto.Mac;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import static pro.veor.notes.cloudlab.CloudIndex.guard;
import static pro.veor.notes.cloudlab.PackedFiles.*;
import static pro.veor.notes.cloudlab.BundleSegmentedV3.need;
import static pro.veor.notes.cloudlab.BundleSegmentedV3.digest;

/** F-shaped last acknowledgement only. Child-build and actual provider activation are separate. */
final class BundleSegmentedPinV3 {
    private static final int CAP=32*1024,MAGIC=0x53563332;
    private static final SecureRandom IVS=new SecureRandom();
    private BundleSegmentedPinV3(){}
    static final class Pin {
        final long sequence;
        final String digest;
        Pin(long sequence,String digest)throws IOException{
            need(sequence>=0&&(sequence==0?"".equals(digest):BundleSegmentedV3.digest(digest)));
            this.sequence=sequence;this.digest=digest;
        }
    }
    private static final class Record {
        final byte[] active,pending;
        Record(byte[] active,byte[] pending){this.active=active;this.pending=pending;}
    }
    private static final class Commit {
        final Pin pin;
        final BundleOpaqueDirectoryV3.Pin index;
        final String old;
        final SortedMap<String,String> members;
        Commit(Pin pin,BundleOpaqueDirectoryV3.Pin index,String old,SortedMap<String,String> members){
            this.pin=pin;this.index=index;this.old=old;this.members=Collections.unmodifiableSortedMap(members);
        }
    }

    /** Caller holds the existing quota ledger; additionally serialize local
     * marker writers on a stable sibling inode (not the atomically replaced marker). */
    private static FileChannel writer(Path marker)throws IOException{
        Path lock=marker.toAbsolutePath().resolveSibling(marker.getFileName()+".writer.lock");
        FileChannel opened=FileChannel.open(lock,StandardOpenOption.CREATE,StandardOpenOption.WRITE,LinkOption.NOFOLLOW_LINKS);
        boolean owned=false;
        try{
            try{owned=opened.tryLock()!=null;}
            catch(java.nio.channels.OverlappingFileLockException concurrent){throw new IOException("Segmented marker already owned");}
            if(!owned)throw new IOException("Segmented marker already owned");
            return opened;
        }finally{if(!owned)opened.close();}
    }

    /** Trusted previous witness is required for every stage/finish, never guessed. */
    static void prepare(Path marker,BundleSegmentedV3.Scope scope,Pin previous,boolean fresh,BundleSegmentedV3.Snapshot candidate,
                        BundleSegmentedV3.Store store,PrivateKey writer,byte[] recovery,byte[] privateState,BooleanSupplier live)throws IOException{
        scope.active(store,live);
        BooleanSupplier bound=()->scope.owns(store)&&live.getAsBoolean();
        need(previous!=null&&candidate!=null&&candidate.index.archive.equals(scope.story)&&previous.sequence<Long.MAX_VALUE);
        BundleOpaqueDirectoryV3.Pin next=candidate.index;
        try(FileChannel owned=writer(marker)){
            guard(bound);
            Record old;
            if(fresh){
                need(previous.sequence==0&&Files.notExists(marker,LinkOption.NOFOLLOW_LINKS));
                old=new Record(new byte[0],new byte[0]);
            }else old=load(marker,scope,privateState);
            need(old.pending.length==0);checkPrevious(scope,old,previous,recovery);
            if(previous.sequence>0)preserve(decode(scope,old.active,recovery),candidate.members);
            verifyParent(scope,store,previous,recovery,bound);
            BundleSegmentedV3.open(scope,next,candidate.members,store,recovery,bound); // Positive read of exact directory root.
            byte[] raw=BundleWriteV2.wire(out->{
                out.writeUTF(scope.context+"commit");out.writeLong(previous.sequence+1);out.writeUTF(previous.digest);
                out.writeUTF(scope.oldV1);out.writeUTF(next.archive);out.writeUTF(next.root);out.writeByte(next.level);out.writeInt(next.rows);
                for(Map.Entry<String,String> member:candidate.members.entrySet()){out.writeUTF(member.getKey());out.writeUTF(member.getValue());}
            });
            byte[] pending=protect(scope,raw,writer,recovery);
            Commit checked=decode(scope,pending,recovery);
            need(checked.old.equals(previous.digest)&&checked.pin.sequence==previous.sequence+1);guard(bound);
            save(marker,scope,privateState,new Record(old.active,pending),bound);
        }
    }
    static Pin finish(Path marker,BundleSegmentedV3.Scope scope,Pin previous,BundleSegmentedV3.Store store,byte[] recovery,
                      byte[] privateState,BooleanSupplier live)throws IOException{
        scope.active(store,live);need(previous!=null&&previous.sequence<Long.MAX_VALUE);
        BooleanSupplier bound=()->scope.owns(store)&&live.getAsBoolean();
        try(FileChannel owned=writer(marker)){
            guard(bound);
            Record record=load(marker,scope,privateState);
            if(record.pending.length==0){
                Commit admitted=decode(scope,record.active,recovery);
                need(admitted.pin.sequence==previous.sequence+1&&admitted.old.equals(previous.digest));
                stabilize(marker);guard(bound);return admitted.pin;
            }
            checkPrevious(scope,record,previous,recovery);
            Commit staged=decode(scope,record.pending,recovery);need(staged.old.equals(previous.digest)&&staged.pin.sequence==previous.sequence+1);
            verifyParent(scope,store,previous,recovery,bound);
            Set<String> previousIds=Collections.emptySet();
            if(previous.sequence>0){
                Commit before=decode(scope,record.active,recovery);
                preserve(before,staged.members);previousIds=before.members.keySet();
            }
            BundleSegmentedV3.View candidate=BundleSegmentedV3.open(scope,staged.index,staged.members,store,recovery,bound);
            candidate.verifyAdded(previousIds,recovery,bound);
            stabilize(marker);
            String received=scope.put(store,"commit",record.pending,bound);need(received.equals(staged.pin.digest));guard(bound);
            save(marker,scope,privateState,new Record(record.pending,new byte[0]),bound);return staged.pin;
        }
    }
    static Pin active(Path marker,BundleSegmentedV3.Scope scope,byte[] recovery,byte[] privateState,BooleanSupplier live)throws IOException{
        guard(live);Record record=load(marker,scope,privateState);
        if(record.active.length==0){guard(live);return new Pin(0,"");}
        Pin pin=decode(scope,record.active,recovery).pin;stabilize(marker);guard(live);return pin;
    }
    static BundleSegmentedV3.View open(BundleSegmentedV3.Scope scope,Pin admitted,BundleSegmentedV3.Store store,byte[] recovery,
                                       BooleanSupplier lease)throws IOException{
        need(admitted!=null&&admitted.sequence>0);
        Commit exact=decode(scope,scope.exact(store,"commit",admitted.digest,CAP,lease),recovery);
        need(exact.pin.sequence==admitted.sequence);return BundleSegmentedV3.open(scope,exact.index,exact.members,store,recovery,lease);
    }

    private static void preserve(Commit previous,Map<String,String> next)throws IOException{
        need(next.size()>previous.members.size());
        for(Map.Entry<String,String> e:previous.members.entrySet())need(e.getValue().equals(next.get(e.getKey())));
    }
    private static void verifyParent(BundleSegmentedV3.Scope scope,BundleSegmentedV3.Store store,Pin previous,
                                     byte[] recovery,BooleanSupplier live)throws IOException{
        if(previous.sequence>0)need(decode(scope,scope.exact(store,"commit",previous.digest,CAP,live),recovery).pin.sequence==previous.sequence);
        if(!scope.oldV1.isEmpty()){
            scope.active(store,live);byte[] v1=store.get(scope.oldV1,CloudIndex.ROOT_MAX);scope.active(store,live);
            need(v1!=null&&v1.length>0&&v1.length<=CloudIndex.ROOT_MAX&&scope.oldV1.endsWith(hex(hash(v1))));
        }
    }
    private static void checkPrevious(BundleSegmentedV3.Scope scope,Record state,Pin expected,byte[] recovery)throws IOException{
        need(expected!=null);
        if(state.active.length==0)need(expected.sequence==0);
        else{
            Pin prior=decode(scope,state.active,recovery).pin;need(prior.sequence==expected.sequence&&prior.digest.equals(expected.digest));
        }
    }
    private static byte[] protect(BundleSegmentedV3.Scope scope,byte[] raw,PrivateKey writer,byte[] recovery)throws IOException{
        byte[] iv=new byte[12],signed=null;IVS.nextBytes(iv);
        try{
            signed=BundleWriteV2.signFixture(raw,writer);
            byte[] encrypted=crypt(Cipher.ENCRYPT_MODE,scope,recovery,iv,signed);
            need(iv.length+encrypted.length<=CAP);
            return BundleWriteV2.wire(out->{out.write(iv);out.write(encrypted);});
        }finally{Arrays.fill(raw,(byte)0);if(signed!=null)Arrays.fill(signed,(byte)0);}
    }
    private static byte[] crypt(int mode,BundleSegmentedV3.Scope scope,byte[] recovery,byte[] iv,byte[] body)throws IOException{
        need(recovery!=null&&recovery.length==32);
        byte[] key=null;
        try{
            Mac hmac=Mac.getInstance("HmacSHA256");hmac.init(new SecretKeySpec(recovery,"HmacSHA256"));
            key=hmac.doFinal(text(scope.context+"commit-key"));
            Cipher cipher=Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(mode,new SecretKeySpec(key,"AES"),new GCMParameterSpec(128,iv));cipher.updateAAD(text(scope.context+"commit-envelope"));
            return cipher.doFinal(body);
        }catch(GeneralSecurityException denied){throw new IOException("Invalid segmented composite envelope");}
        finally{if(key!=null)Arrays.fill(key,(byte)0);}
    }
    private static Commit decode(BundleSegmentedV3.Scope scope,byte[] record,byte[] recovery)throws IOException{
        need(record!=null&&record.length>28&&record.length<=CAP);
        byte[] signed=crypt(Cipher.DECRYPT_MODE,scope,recovery,Arrays.copyOf(record,12),Arrays.copyOfRange(record,12,record.length));
        byte[] raw;
        try{raw=BundleReadV2.verify(signed,scope.author.signingKey);}finally{Arrays.fill(signed,(byte)0);}
        try(DataInputStream in=new DataInputStream(new ByteArrayInputStream(raw))){
            need(in.readUTF().equals(scope.context+"commit"));
            long sequence=in.readLong();String old=in.readUTF();
            need(sequence>0&&(sequence==1?old.isEmpty():digest(old))&&scope.oldV1.equals(in.readUTF()));
            BundleOpaqueDirectoryV3.Pin tree=new BundleOpaqueDirectoryV3.Pin(in.readUTF(),in.readUTF(),in.readUnsignedByte(),in.readInt());
            need(tree.rows<=128&&scope.story.equals(tree.archive));
            SortedMap<String,String> members=new TreeMap<>();String prior="";
            for(int i=0;i<tree.rows;i++){
                String id=in.readUTF(),descriptor=in.readUTF();
                need(BundleOpaqueDirectoryV3.accepts(id)&&prior.compareTo(id)<0&&digest(descriptor));
                members.put(id,descriptor);prior=id;
            }
            need(in.read()==-1);return new Commit(new Pin(sequence,hex(hash(record))),tree,old,members);
        }finally{Arrays.fill(raw,(byte)0);}
    }
    private static Record load(Path file,BundleSegmentedV3.Scope scope,byte[] key)throws IOException{
        try(FileChannel opened=FileChannel.open(file,StandardOpenOption.READ,LinkOption.NOFOLLOW_LINKS);
            DataInputStream stream=new DataInputStream(java.nio.channels.Channels.newInputStream(opened))){
            long length=opened.size();need(length>32&&length<=2*CAP+1024);
            byte[] raw=bytes(stream,(int)length-32);byte[] proof=bytes(stream,32);
            need(stream.read()==-1&&MessageDigest.isEqual(mac(scope,key,raw),proof));
            try(DataInputStream in=new DataInputStream(new ByteArrayInputStream(raw))){
                need(in.readInt()==MAGIC&&in.readUTF().equals(scope.context));int a=in.readInt();need(a>=0&&a<=CAP);
                byte[] active=bytes(in,a);int p=in.readInt();need(p>=0&&p<=CAP);
                byte[] pending=bytes(in,p);need(in.read()==-1&&(a>0||p>0));return new Record(active,pending);
            }
        }
    }
    private static void save(Path path,BundleSegmentedV3.Scope scope,byte[] key,Record record,BooleanSupplier live)throws IOException{
        byte[] raw=BundleWriteV2.wire(out->{
            out.writeInt(MAGIC);out.writeUTF(scope.context);out.writeInt(record.active.length);out.write(record.active);
            out.writeInt(record.pending.length);out.write(record.pending);
        });
        Path parent=path.toAbsolutePath().getParent(),temporary=Files.createTempFile(parent,"segment-pin-", ".tmp");
        try{
            try(FileOutputStream file=new FileOutputStream(temporary.toFile())){
                file.write(raw);file.write(mac(scope,key,raw));file.getFD().sync();
            }
            guard(live);Files.move(temporary,path,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
            forceDirectory(parent);guard(live);
        }finally{Files.deleteIfExists(temporary);}
    }
    private static void stabilize(Path file)throws IOException{
        try(FileChannel channel=FileChannel.open(file,StandardOpenOption.WRITE)){channel.force(true);}
        forceDirectory(file.toAbsolutePath().getParent());
    }
    private static void forceDirectory(Path folder)throws IOException{
        try(FileChannel parent=FileChannel.open(folder,StandardOpenOption.READ)){parent.force(true);}
    }
    private static byte[] mac(BundleSegmentedV3.Scope scope,byte[] key,byte[] raw)throws IOException{
        need(key!=null&&key.length==32);
        try{Mac m=Mac.getInstance("HmacSHA256");m.init(new SecretKeySpec(key,"HmacSHA256"));
            m.update(text(scope.context+"private-pin"));return m.doFinal(raw);
        }catch(GeneralSecurityException denied){throw new IOException("Invalid segmented journal key");}
    }
    private static byte[] bytes(DataInputStream in,int n)throws IOException{byte[] body=new byte[n];in.readFully(body);return body;}
}
