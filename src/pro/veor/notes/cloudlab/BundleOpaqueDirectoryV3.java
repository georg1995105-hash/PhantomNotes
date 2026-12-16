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

/** Fixture-only V3 metadata shape. Not a V1/V2 route, member parser, or provider namespace. */
final class BundleOpaqueDirectoryV3 {
    private static final String DOMAIN="notes/local-prototype/v3/opaque-directory/";
    static final int WIRE_LIMIT=8*1024, ROW_CAP=50_000, MAX_LEVEL=3;
    private static final int PLAIN_LIMIT=WIRE_LIMIT-12-16-2-128; // nonce, AEAD tag, signature prefix and worst signature
    private static final SecureRandom IVS=new SecureRandom();
    interface Reader {
        byte[] get(String exactAddress,int max)throws IOException;
    }
    interface Seal { byte[] create()throws IOException; }
    interface FixtureStore extends Reader {
        default byte[] stable(String domain,byte[] identity,Seal factory)throws IOException{return factory.create();}
        default void admit(String exact,byte[] sealed,BooleanSupplier live)throws IOException{
            ImmutablePut.admit(exact,sealed,this::get,this::putIfAbsent,live);
        }
        void putIfAbsent(String exactAddress,byte[] encrypted)throws IOException;
    }
    private BundleOpaqueDirectoryV3(){}

    /** These are exact current opaque identifiers, never inferred logical file IDs. */
    static boolean accepts(String id){
        if(id==null)return false;
        int n=id.length();
        if(n!=64&&(n!=89||id.charAt(64)!='_'))return false;
        for(int i=0;i<n;i++){
            if(i==64)continue;
            char c=id.charAt(i);
            if(!('0'<=c&&c<='9'||'a'<=c&&c<='f'))return false;
        }
        return true;
    }
    private static boolean digest(String s){return s!=null&&s.length()==64&&accepts(s);}
    private static void need(boolean valid)throws IOException{if(!valid)throw new IOException("Invalid opaque directory proof");}

    static final class Locator {
        final String id,table;
        final int ordinal,size;
        private final byte[] hash;
        Locator(String id,String table,int ordinal,int size,byte[] hash)throws IOException{
            need(accepts(id)&&digest(table)&&ordinal>=0&&ordinal<24&&size>0&&size<=128*1024&&hash!=null&&hash.length==32);
            this.id=id;this.table=table;this.ordinal=ordinal;this.size=size;this.hash=hash.clone();
        }
        byte[] expectedHash(){return hash.clone();}
    }
    static final class Pin {
        final String archive,root;
        final int level,rows;
        Pin(String archive,String root,int level,int rows)throws IOException{
            need(digest(archive)&&digest(root)&&level>=0&&level<=MAX_LEVEL&&rows>0&&rows<=ROW_CAP);
            this.archive=archive;this.root=root;this.level=level;this.rows=rows;
        }
    }
    private static final class Fence {
        final String first,last;
        final int rows;
        final byte[] hash;
        Fence(String first,String last,int rows,byte[] hash)throws IOException{
            need(accepts(first)&&accepts(last)&&first.compareTo(last)<=0&&rows>0&&rows<=ROW_CAP&&hash.length==32);
            this.first=first;this.last=last;this.rows=rows;this.hash=hash;
        }
    }
    private static final class Scope {
        final String prefix,context;
        final PublicKey signingKey;
        Scope(CloudRoster.Verified roster,String author,String witness)throws IOException{
            need(roster!=null&&author!=null&&digest(witness));
            CloudRoster.Member admitted=roster.members.get(author);
            need(admitted!=null&&admitted.reservedBytes>0);
            String base=roster.vault+"/"+author+"/e"+roster.epoch+"/";
            signingKey=admitted.signingKey;prefix="proto-v3-opaque/"+base;
            context=DOMAIN+base+roster.fingerprint+"/"+witness+"/";
        }
        String exact(String digest,int level){return prefix+(level==0?"page/":"fence/")+digest;}
    }
    private static final class Node {
        final int level,rows;
        final String first,last;
        final List<Locator> leaves;
        final List<Fence> children;
        Node(int level,int rows,String first,String last,List<Locator> leaves,List<Fence> children){
            this.level=level;this.rows=rows;this.first=first;this.last=last;this.leaves=leaves;this.children=children;
        }
    }

    /** The caller already trusts both the scope's archive witness and the exact
     * V3 root digest. No untrusted history selection, accepted-input inference,
     * payload routes, or lookups against an actual provider are added. */
    static View openFixture(CloudRoster.Verified roster,String author,Pin pin,Reader remote,byte[] recovery,BooleanSupplier live)throws IOException{
        need(pin!=null&&remote!=null&&live!=null);
        Scope scope=new Scope(roster,author,pin.archive);
        Node root=load(scope,pin.root,pin.level,pin.rows,null,remote,recovery,live);
        return new View(scope,root,remote,live);
    }
    static final class View {
        private final Scope scope;
        private final Node root;
        private final Reader remote;
        private final BooleanSupplier lease;
        private View(Scope scope,Node root,Reader remote,BooleanSupplier lease){
            this.scope=scope;this.root=root;this.remote=remote;this.lease=lease;
        }
        /** Traverse the signed root, not a bucket listing. Each page is fetched exactly once. */
        List<Locator> rows(byte[] recovery,BooleanSupplier current)throws IOException{
            BooleanSupplier live=()->lease.getAsBoolean()&&current.getAsBoolean();
            List<Locator> rows=new ArrayList<>(root.rows);
            collect(root,recovery,live,rows);
            guard(live);need(rows.size()==root.rows);
            return Collections.unmodifiableList(rows);
        }
        private void collect(Node node,byte[] recovery,BooleanSupplier live,List<Locator> out)throws IOException{
            guard(live);
            if(node.level==0)out.addAll(node.leaves);
            else for(Fence child:node.children)
                collect(load(scope,hex(child.hash),node.level-1,child.rows,child,remote,recovery,live),recovery,live,out);
        }
        Optional<Locator> lookup(String id,byte[] recovery,BooleanSupplier current)throws IOException{
            need(accepts(id)&&current!=null);
            BooleanSupplier live=()->lease.getAsBoolean()&&current.getAsBoolean();
            guard(live);
            Node node=root;
            while(node.level>0){
                Fence candidate=search(node.children,id);
                if(candidate==null){guard(live);return Optional.empty();}
                node=load(scope,hex(candidate.hash),node.level-1,candidate.rows,candidate,remote,recovery,live);
            }
            int low=0,high=node.leaves.size()-1;
            while(low<=high){
                int middle=(low+high)>>>1;Locator row=node.leaves.get(middle);int order=id.compareTo(row.id);
                if(order==0){guard(live);return Optional.of(row);}
                if(order<0)high=middle-1;else low=middle+1;
            }
            guard(live);return Optional.empty();
        }
    }
    private static Fence search(List<Fence> fences,String id){
        int low=0,high=fences.size()-1;
        while(low<=high){
            int middle=(low+high)>>>1;Fence fence=fences.get(middle);
            if(id.compareTo(fence.first)<0)high=middle-1;
            else if(id.compareTo(fence.last)>0)low=middle+1;
            else return fence;
        }
        return null;
    }
    private static Node load(Scope scope,String expected,int level,int expectedRows,Fence fence,Reader remote,byte[] recovery,
                             BooleanSupplier live)throws IOException{
        need(digest(expected)&&level>=0&&level<=MAX_LEVEL);
        guard(live);byte[] envelope=remote.get(scope.exact(expected,level),WIRE_LIMIT);guard(live);
        need(envelope!=null&&envelope.length>28&&envelope.length<=WIRE_LIMIT&&expected.equals(hex(hash(envelope))));
        byte[] raw=decode(scope,level,envelope,recovery);
        try(DataInputStream in=new DataInputStream(new ByteArrayInputStream(raw))){
            need(scope.context.equals(in.readUTF())&&in.readUnsignedByte()==level);
            String first=in.readUTF(),last=in.readUTF();int rows=in.readInt(),count=in.readUnsignedShort();
            need(accepts(first)&&accepts(last)&&first.compareTo(last)<=0&&rows==expectedRows&&rows>0&&rows<=ROW_CAP&&
                count>0&&count<=rows&&count<=WIRE_LIMIT/(level==0?135:168)&&
                (fence==null||fence.first.equals(first)&&fence.last.equals(last)));
            List<Locator> leaves=new ArrayList<>(level==0?count:0);
            List<Fence> children=new ArrayList<>(level==0?0:count);
            Set<String> childAddresses=new HashSet<>();
            String prior="";
            int sum=0;
            for(int i=0;i<count;i++){
                String from,to;int entries;
                if(level==0){
                    String id=in.readUTF();String table=hex(bytes(in,32));
                    Locator row=new Locator(id,table,in.readUnsignedByte(),in.readInt(),bytes(in,32));leaves.add(row);
                    from=row.id;to=row.id;entries=1;
                }else{
                    Fence child=new Fence(in.readUTF(),in.readUTF(),in.readInt(),bytes(in,32));
                    need(childAddresses.add(hex(child.hash)));children.add(child);
                    from=child.first;to=child.last;entries=child.rows;
                }
                need(prior.compareTo(from)<0&&(i!=0||first.equals(from))&&(i!=count-1||last.equals(to))&&entries<=rows-sum);
                sum+=entries;prior=to;
            }
            need(sum==rows&&in.read()==-1);guard(live);
            return new Node(level,rows,first,last,leaves,children);
        }finally{Arrays.fill(raw,(byte)0);}
    }

    /** The test-supplied rows stand in for positively admitted member locators.
     * This codec does not reinterpret any old V2 TOC's short IDs as V3 rows. */
    static Pin publishFixture(CloudRoster.Verified roster,String author,String archive,Collection<Locator> supplied,
                              FixtureStore remote,PrivateKey writer,byte[] recovery,BooleanSupplier live)throws IOException{
        need(supplied!=null&&supplied.size()>0&&supplied.size()<=ROW_CAP&&remote!=null);
        guard(live);Scope scope=new Scope(roster,author,archive);
        PackageWire.verify(PackageWire.sign(text(scope.context+"writer-proof"),writer),scope.signingKey);
        SortedMap<String,Locator> rows=new TreeMap<>();
        for(Locator row:supplied){need(row!=null&&rows.size()<ROW_CAP&&rows.put(row.id,row)==null);}
        need(rows.size()==supplied.size());
        List<Fence> level=pages(scope,new ArrayList<>(rows.values()),new Shape<Locator>(){
            public String first(Locator r){return r.id;}
            public String last(Locator r){return r.id;}
            public int rows(Locator r){return 1;}
            public int cost(Locator r){return utf(r.id)+32+1+4+32;}
            public void write(DataOutputStream out,Locator r)throws IOException{
                out.writeUTF(r.id);out.write(unhex(r.table));out.writeByte(r.ordinal);out.writeInt(r.size);out.write(r.hash);
            }
        },0,remote,writer,recovery,live);
        int height=0;
        while(level.size()>1){
            need(++height<=MAX_LEVEL);
            level=pages(scope,level,new Shape<Fence>(){
                public String first(Fence p){return p.first;}
                public String last(Fence p){return p.last;}
                public int rows(Fence p){return p.rows;}
                public int cost(Fence p){return utf(p.first)+utf(p.last)+4+32;}
                public void write(DataOutputStream out,Fence p)throws IOException{
                    out.writeUTF(p.first);out.writeUTF(p.last);out.writeInt(p.rows);out.write(p.hash);
                }
            },height,remote,writer,recovery,live);
        }
        guard(live);Fence root=level.get(0);
        return new Pin(archive,hex(root.hash),height,root.rows);
    }
    private interface Shape<T> {
        String first(T v);String last(T v);int rows(T v);int cost(T v);
        void write(DataOutputStream out,T v)throws IOException;
    }
    private static <T> List<Fence> pages(Scope scope,List<T> sorted,Shape<T> shape,int level,FixtureStore remote,
                                         PrivateKey writer,byte[] recovery,BooleanSupplier live)throws IOException{
        List<Fence> out=new ArrayList<>();
        for(int start=0;start<sorted.size();){
            guard(live);
            String first=shape.first(sorted.get(start));int stop=start,body=0,rows=0;
            while(stop<sorted.size()){
                T next=sorted.get(stop);
                int withNext=body+shape.cost(next);
                // Exact modified UTF cost for the admitted ASCII; this includes
                // the variable start/end fence lengths, not merely a row count.
                int head=utf(scope.context)+1+utf(first)+utf(shape.last(next))+4+2;
                if(head+withNext>PLAIN_LIMIT)break;
                body=withNext;rows+=shape.rows(next);stop++;
            }
            need(start<stop);
            List<T> bodyRows=sorted.subList(start,stop);String last=shape.last(sorted.get(stop-1));
            int total=rows,expected=utf(scope.context)+1+utf(first)+utf(last)+4+2+body;
            byte[] raw=PackageWire.wire(wire->{
                wire.writeUTF(scope.context);wire.writeByte(level);wire.writeUTF(first);wire.writeUTF(last);
                wire.writeInt(total);wire.writeShort(bodyRows.size());
                for(T row:bodyRows)shape.write(wire,row);
            });
            need(raw.length==expected&&raw.length<=PLAIN_LIMIT);
            byte[] sealed=remote.stable("directory",raw,()->encode(scope,level,raw,writer,recovery));
            byte[] head=hash(sealed);
            String key=scope.exact(hex(head),level);
            remote.admit(key,sealed,live);
            out.add(new Fence(first,last,rows,head));start=stop;
        }
        return out;
    }
    private static int utf(String ascii){return 2+ascii.length();}
    private static byte[] unhex(String value){
        byte[] raw=new byte[32];
        for(int i=0;i<raw.length;i++)raw[i]=(byte)(Character.digit(value.charAt(2*i),16)*16+Character.digit(value.charAt(2*i+1),16));
        return raw;
    }
    private static byte[] bytes(DataInputStream input,int n)throws IOException{byte[] b=new byte[n];input.readFully(b);return b;}
    private static byte[] encode(Scope scope,int level,byte[] raw,PrivateKey writer,byte[] recovery)throws IOException{
        byte[] signed=null;
        try{
            byte[] iv=new byte[12];IVS.nextBytes(iv);
            signed=PackageWire.sign(raw,writer);
            byte[] encrypted=crypt(Cipher.ENCRYPT_MODE,scope,level,recovery,iv,signed);
            need(iv.length+encrypted.length<=WIRE_LIMIT);
            return PackageWire.wire(wire->{wire.write(iv);wire.write(encrypted);});
        }finally{Arrays.fill(raw,(byte)0);if(signed!=null)Arrays.fill(signed,(byte)0);}
    }
    private static byte[] decode(Scope scope,int level,byte[] envelope,byte[] recovery)throws IOException{
        byte[] signed=crypt(Cipher.DECRYPT_MODE,scope,level,recovery,Arrays.copyOf(envelope,12),Arrays.copyOfRange(envelope,12,envelope.length));
        try{return PackageWire.verify(signed,scope.signingKey);}finally{Arrays.fill(signed,(byte)0);}
    }
    private static byte[] crypt(int mode,Scope scope,int level,byte[] recovery,byte[] iv,byte[] wire)throws IOException{
        need(recovery!=null&&recovery.length==32);
        byte[] key=null;
        try{
            Mac mac=Mac.getInstance("HmacSHA256");mac.init(new SecretKeySpec(recovery,"HmacSHA256"));
            key=mac.doFinal(text(scope.context+"cipher/"+level));
            Cipher aes=Cipher.getInstance("AES/GCM/NoPadding");
            aes.init(mode,new SecretKeySpec(key,"AES"),new GCMParameterSpec(128,iv));
            aes.updateAAD(text(scope.context+"metadata/"+level));
            return aes.doFinal(wire);
        }catch(GeneralSecurityException denied){throw new IOException("Invalid opaque directory authentication");}
        finally{if(key!=null)Arrays.fill(key,(byte)0);}
    }
}
