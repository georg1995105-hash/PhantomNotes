package pro.veor.notes.cloudlab;

import java.io.*;
import java.security.*;
import java.util.*;
import java.util.function.BooleanSupplier;
import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import static pro.veor.notes.cloudlab.CloudIndex.guard;
import static pro.veor.notes.cloudlab.PackedFiles.*;

/** Laboratory locator overlay. Existing V1/V2 transport scopes reject its
 * namespace, so neither the app nor a real service can access it. */
final class BundleDirectoryV2 {
    private static final String DOMAIN="notes/local-prototype/v2/directory-v1/";
    private static final int PAGE_ROWS=64, MAX_ROWS=1024, MAX_PAGES=MAX_ROWS/PAGE_ROWS, DOC=8192;
    private static final SecureRandom NONCES=new SecureRandom();
    interface FixtureStore extends BundleReadV2.ReadStore {
        void putDirectoryIfAbsent(String key,byte[] payload)throws IOException;
    }
    private BundleDirectoryV2(){}
    static final class Pin {
        final int sequence;
        final String archiveDigest,dirDigest;
        Pin(int sequence,String archiveDigest,String dirDigest)throws IOException{
            need(sequence>0&&digest(archiveDigest)&&digest(dirDigest));this.sequence=sequence;
            this.archiveDigest=archiveDigest;this.dirDigest=dirDigest;
        }
    }
    private static final class Scope {
        final CloudRoster.Verified roster;
        final String author,prefix,archive,context;
        final int sequence;
        final PublicKey signingKey;
        Scope(CloudRoster.Verified roster,String author,int sequence,String archive)throws IOException{
            need(roster!=null&&author!=null&&sequence>0&&digest(archive));
            CloudRoster.Member proof=roster.members.get(author);need(proof!=null&&proof.reservedBytes>0);
            this.roster=roster;this.author=author;this.sequence=sequence;this.archive=archive;signingKey=proof.signingKey;
            String binding=roster.vault+"/"+author+"/e"+roster.epoch+"/";
            prefix="proto-v2-directory/"+binding;
            context=DOMAIN+binding+roster.fingerprint+"/"+sequence+"/"+archive+"/";
        }
        String exact(String kind,byte[] wire){return prefix+kind+"/"+hex(hash(wire));}
        boolean exactKey(String candidate,String kind){
            String expected=prefix+kind+"/";
            return candidate.startsWith(expected)&&digest(candidate.substring(expected.length()));
        }
        byte[] get(BundleReadV2.ReadStore transport,String address,String kind,BooleanSupplier live)throws IOException{
            need(exactKey(address,kind));guard(live);
            byte[] result=transport.get(address,DOC);guard(live);
            need(result!=null&&result.length>28&&result.length<=DOC&&address.equals(exact(kind,result)));
            return result;
        }
        BundleReadV2.VerifiedIndex archive(BundleReadV2.ReadStore transport,BooleanSupplier live)throws IOException{
            return BundleReadV2.pinnedFixtureIndex(roster,author,sequence,archive,transport,live);
        }
    }
    private static final class Row {
        final String id;
        final int table,frame,bytes;
        final byte[] hash;
        Row(String id,int table,int frame,int bytes,byte[] hash){
            this.id=id;this.table=table;this.frame=frame;this.bytes=bytes;this.hash=hash;
        }
        boolean matches(BundleReadV2.Member member){
            return id.equals(member.id())&&frame==member.frameOrdinal()&&bytes==member.size()&&
                MessageDigest.isEqual(hash,member.expectedHash());
        }
    }
    private static final class Page {
        final String first,last,object;
        final int count;
        Page(String first,String last,String object,int count){this.first=first;this.last=last;this.object=object;this.count=count;}
    }

    /** Old history cannot be promoted implicitly: exact current archive and
     * independent directory hash are pre-established by the caller. */
    static View openFixture(CloudRoster.Verified roster,String author,Pin pin,BundleReadV2.ReadStore read,
                            byte[] recovery,BooleanSupplier live)throws IOException{
        need(pin!=null);
        Scope scope=new Scope(roster,author,pin.sequence,pin.archiveDigest);
        BundleReadV2.VerifiedIndex archive=scope.archive(read,live);
        byte[] wire=scope.get(read,scope.prefix+"root/"+pin.dirDigest,"root",live);
        byte[] raw=decode(scope,"root",wire,recovery);
        try(DataInputStream in=input(raw)){
            need(in.readUTF().equals(scope.context+"root"));
            int total=in.readInt(),count=in.readUnsignedShort();
            need(total>0&&total<=MAX_ROWS&&total==archive.visibleMembers()&&count==(total+PAGE_ROWS-1)/PAGE_ROWS);
            List<Page> pages=new ArrayList<>(count);
            Set<String> seen=new HashSet<>();
            String prior="";
            for(int i=0,remaining=total;i<count;i++){
                String first=in.readUTF(),last=in.readUTF(),address=in.readUTF();
                int rows=in.readUnsignedShort();
                need(id(first)&&id(last)&&first.compareTo(last)<=0&&prior.compareTo(first)<0&&
                    scope.exactKey(address,"page")&&seen.add(address)&&rows==Math.min(PAGE_ROWS,remaining));
                pages.add(new Page(first,last,address,rows));prior=last;remaining-=rows;
            }
            need(in.read()==-1);guard(live);
            return new View(scope,archive,pages);
        }finally{Arrays.fill(raw,(byte)0);}
    }

    static final class View {
        private final Scope scope;
        private final BundleReadV2.VerifiedIndex archive;
        private final List<Page> pages;
        private View(Scope scope,BundleReadV2.VerifiedIndex archive,List<Page> pages){
            this.scope=scope;this.archive=archive;this.pages=pages;
        }
        int pageCount(){return pages.size();}
        void requireArchiveLinks(String previous,String legacy)throws IOException{
            need(archive.previousAddress().equals(previous)&&archive.legacyAddress().equals(legacy));
        }
        Optional<BundleReadV2.Member> lookup(String file,BundleReadV2.ReadStore read,byte[] recovery,BooleanSupplier live)throws IOException{
            need(id(file));guard(live);
            int low=0,high=pages.size()-1;
            while(low<=high){
                int mid=(low+high)>>>1;Page page=pages.get(mid);
                if(file.compareTo(page.first)<0)high=mid-1;
                else if(file.compareTo(page.last)>0)low=mid+1;
                else return within(file,mid,page,read,recovery,live);
            }
            guard(live);return Optional.empty(); // Not the same result as failed auth/read.
        }
        private Optional<BundleReadV2.Member> within(String file,int slot,Page page,BundleReadV2.ReadStore read,byte[] recovery,
                                                     BooleanSupplier live)throws IOException{
            Row selected=checkedRow(file,slot,page,read,recovery,live);
            if(selected==null)return Optional.empty();
            BundleReadV2.Member member=archive.tableAt(selected.table,recovery,read,live).member(file);
            need(selected.matches(member));guard(live);
            return Optional.of(member);
        }
        void verifyEveryPage(BundleReadV2.ReadStore read,byte[] recovery,BooleanSupplier live)throws IOException{
            for(int i=0;i<pages.size();i++)checkedRow(null,i,pages.get(i),read,recovery,live);
        }
        private Row checkedRow(String file,int slot,Page page,BundleReadV2.ReadStore read,byte[] recovery,
                               BooleanSupplier live)throws IOException{
            byte[] raw=decode(scope,"page/"+slot,scope.get(read,page.object,"page",live),recovery);
            Row selected=null;
            try(DataInputStream in=input(raw)){
                need(in.readUTF().equals(scope.context+"page/"+slot)&&in.readUnsignedShort()==page.count);
                String last="";
                for(int i=0;i<page.count;i++){
                    String id=in.readUTF();
                    int table=in.readUnsignedShort(),frame=in.readUnsignedByte(),clear=in.readInt();
                    byte[] hash=new byte[32];in.readFully(hash);
                    need(id(id)&&last.compareTo(id)<0&&table<archive.tableCount()&&frame<24&&clear>0&&clear<=128*1024&&
                        (i!=0||id.equals(page.first))&&(i!=page.count-1||id.equals(page.last)));
                    if(id.equals(file))selected=new Row(id,table,frame,clear,hash);
                    last=id;
                }
                need(in.read()==-1);guard(live);
            }finally{Arrays.fill(raw,(byte)0);}
            return selected;
        }
    }

    static final class Part {
        final String key;
        final byte[] body;
        Part(String key,byte[] body)throws IOException{
            need(key!=null&&key.length()<=196&&body!=null&&body.length>28&&body.length<=DOC&&key.endsWith(hex(hash(body))));
            this.key=key;this.body=body;
        }
    }
    static final class Draft {
        final Pin pin;
        final List<Part> parts; // Pages in order, then exact signed directory root.
        private Draft(Pin pin,List<Part> parts){this.pin=pin;this.parts=parts;}
    }
    private interface CheckedSink {void confirm(Part page)throws IOException;}

    /** Additive fixture publisher. The caller supplies explicit authorized
     * active IDs; retention or presence in an older TOC alone is not activation.
     * Each supplied ID needs exactly one authenticated accepted member. */
    static Pin publishFixture(CloudRoster.Verified roster,String author,int sequence,String archiveDigest,Collection<String> activeIds,
                              FixtureStore store,PrivateKey writer,byte[] recovery,BooleanSupplier live)throws IOException{
        Draft draft=draft(roster,author,sequence,archiveDigest,activeIds,store,writer,recovery,live,
            page->ImmutablePut.admit(page.key,page.body,store::get,store::putDirectoryIfAbsent,live));
        Part root=draft.parts.get(draft.parts.size()-1);
        ImmutablePut.admit(root.key,root.body,store::get,store::putDirectoryIfAbsent,live);
        return draft.pin;
    }
    static Draft stageFixture(CloudRoster.Verified roster,String author,int sequence,String archiveDigest,Collection<String> activeIds,
                              BundleReadV2.ReadStore read,PrivateKey writer,byte[] recovery,BooleanSupplier live)throws IOException{
        return draft(roster,author,sequence,archiveDigest,activeIds,read,writer,recovery,live,null);
    }
    private static Draft draft(CloudRoster.Verified roster,String author,int sequence,String archiveDigest,Collection<String> activeIds,
                               BundleReadV2.ReadStore read,PrivateKey writer,byte[] recovery,BooleanSupplier live,
                               CheckedSink eagerlyConfirm)throws IOException{
        guard(live);Scope scope=new Scope(roster,author,sequence,archiveDigest);
        BundleReadV2.verify(BundleWriteV2.signFixture(text(scope.context+"writer"),writer),scope.signingKey);
        BundleReadV2.VerifiedIndex archive=scope.archive(read,live);
        need(activeIds!=null&&activeIds.size()==archive.visibleMembers()&&activeIds.size()>0&&activeIds.size()<=MAX_ROWS);
        Set<String> selected=new HashSet<>();
        for(String id:activeIds)need(id(id)&&selected.add(id));
        Map<String,Row> all=new TreeMap<>();
        for(int ordinal=0;ordinal<archive.tableCount();ordinal++){
            for(BundleReadV2.Member member:archive.tableAt(ordinal,recovery,read,live).members()){
                // This additive wire has no retained-only or replacement row flag.
                // Never silently filter a previously accepted member from the active set.
                need(selected.contains(member.id()));
                Row row=new Row(member.id(),ordinal,member.frameOrdinal(),(int)member.size(),member.expectedHash());
                need(all.put(row.id,row)==null); // No interpretation of conflicting revisions / inferred deletion.
            }
        }
        need(all.keySet().equals(selected));
        List<Row> ordered=new ArrayList<>(all.values());
        List<Page> pages=new ArrayList<>();
        List<Part> parts=new ArrayList<>();
        for(int offset=0;offset<ordered.size();offset+=PAGE_ROWS){
            List<Row> portion=ordered.subList(offset,Math.min(ordered.size(),offset+PAGE_ROWS));
            int ordinal=pages.size();guard(live);
            byte[] page=encode(scope,"page/"+ordinal,recovery,writer,out->{
                out.writeShort(portion.size());
                for(Row row:portion){
                    out.writeUTF(row.id);out.writeShort(row.table);out.writeByte(row.frame);out.writeInt(row.bytes);out.write(row.hash);
                }
            });
            String address=scope.exact("page",page);
            Part part=new Part(address,page);parts.add(part);
            if(eagerlyConfirm!=null)eagerlyConfirm.confirm(part);
            pages.add(new Page(portion.get(0).id,portion.get(portion.size()-1).id,address,portion.size()));
        }
        need(pages.size()<=MAX_PAGES);guard(live);
        byte[] root=encode(scope,"root",recovery,writer,out->{
            out.writeInt(all.size());out.writeShort(pages.size());
            for(Page page:pages){
                out.writeUTF(page.first);out.writeUTF(page.last);out.writeUTF(page.object);out.writeShort(page.count);
            }
        });
        String address=scope.exact("root",root);
        parts.add(new Part(address,root));
        return new Draft(new Pin(sequence,archiveDigest,hex(hash(root))),Collections.unmodifiableList(parts));
    }

    private static byte[] encode(Scope scope,String purpose,byte[] recovery,PrivateKey writer,BundleWriteV2.Wire body)throws IOException{
        byte[] raw=BundleWriteV2.wire(out->{out.writeUTF(scope.context+purpose);body.write(out);});
        byte[] signed=null;
        try{
            signed=BundleWriteV2.signFixture(raw,writer);
            byte[] iv=new byte[12];NONCES.nextBytes(iv);
            byte[] cipher=crypt(Cipher.ENCRYPT_MODE,scope,purpose,recovery,iv,signed);
            need(iv.length+cipher.length<=DOC);
            return BundleWriteV2.wire(out->{out.write(iv);out.write(cipher);});
        }finally{Arrays.fill(raw,(byte)0);if(signed!=null)Arrays.fill(signed,(byte)0);}
    }
    private static byte[] decode(Scope scope,String purpose,byte[] wire,byte[] recovery)throws IOException{
        byte[] signed=crypt(Cipher.DECRYPT_MODE,scope,purpose,recovery,Arrays.copyOf(wire,12),Arrays.copyOfRange(wire,12,wire.length));
        try{return BundleReadV2.verify(signed,scope.signingKey);}finally{Arrays.fill(signed,(byte)0);}
    }
    private static byte[] crypt(int mode,Scope scope,String purpose,byte[] recovery,byte[] iv,byte[] input)throws IOException{
        need(recovery!=null&&recovery.length==32);
        byte[] derived=null;
        try{
            Mac mac=Mac.getInstance("HmacSHA256");mac.init(new SecretKeySpec(recovery,"HmacSHA256"));
            derived=mac.doFinal(text(scope.context+"cipher/"+purpose));
            Cipher aes=Cipher.getInstance("AES/GCM/NoPadding");
            aes.init(mode,new SecretKeySpec(derived,"AES"),new GCMParameterSpec(128,iv));
            aes.updateAAD(text(scope.context+"auth/"+purpose));return aes.doFinal(input);
        }catch(GeneralSecurityException denied){throw new IOException("Invalid bundle directory authentication");}
        finally{if(derived!=null)Arrays.fill(derived,(byte)0);}
    }
    private static DataInputStream input(byte[] raw){return new DataInputStream(new ByteArrayInputStream(raw));}
    private static boolean id(String s){return s!=null&&s.matches("[a-z0-9-]{1,48}");}
    private static boolean digest(String s){return s!=null&&s.matches("[0-9a-f]{64}");}
    private static void need(boolean valid)throws IOException{if(!valid)throw new IOException("Invalid bundle directory proof");}
}
