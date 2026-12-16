package pro.veor.notes.cloudlab;

import java.io.*;
import java.security.*;
import java.util.*;
import java.util.function.BooleanSupplier;
import static pro.veor.notes.cloudlab.CloudIndex.guard;
import static pro.veor.notes.cloudlab.PackedFiles.*;

/** Only an externally pinned composite may expose a fixture directory. Raw
 * archive/dir children are not a successful commit and never used as fallback.
 * No list, production transport, new enrollment or application call site. */
final class BundleCompositeV2 {
    private static final String DOMAIN="notes/local-prototype/v2/composite-v1/";
    static final int CAP=4096, PARTS=17, PART_CAP=8192;
    /** Reserved interface for the in-memory/disk fixture; the existing V1/V2
     * HTTPS clients do not implement it or accept these commit/directory keys. */
    interface Reader extends BundleReadV2.ReadStore {String fixtureIdentity();}
    interface Store extends BundleWriteV2.Store,Reader {}
    private BundleCompositeV2(){}
    static final class Pin {
        final BundleWriteV2.Pin archive;
        final String commit;
        Pin(int sequence,String content,String commit)throws IOException{
            archive=new BundleWriteV2.Pin(sequence,content);
            need(sequence==0?"".equals(commit):digest(commit));this.commit=commit;
        }
    }
    static final class Commit {
        final Pin pin;
        final BundleDirectoryV2.Pin directory;
        final String previousContent;
        private Commit(Pin pin,String dir,String previousContent)throws IOException{
            this.pin=pin;directory=new BundleDirectoryV2.Pin(pin.archive.sequence,pin.archive.hash,dir);
            this.previousContent=previousContent;
        }
    }
    static String prefix(BundleWriteV2.Admission scope){
        return "proto-v2-directory/"+scope.roster.vault+"/"+scope.author.device+"/e"+scope.roster.epoch+"/";
    }
    static String key(BundleWriteV2.Admission scope,String digest)throws IOException{
        need(digest(digest));return prefix(scope)+"commit/"+digest;
    }
    static boolean part(BundleWriteV2.Admission scope,String key,String kind){
        String start=prefix(scope)+kind+"/";return key.startsWith(start)&&digest(key.substring(start.length()));
    }
    private static String context(BundleWriteV2.Admission scope){return DOMAIN+scope.scope+"/"+scope.author.device+"/"+scope.scopeId;}
    static byte[] seal(BundleWriteV2.Admission scope,Pin previous,BundleDirectoryV2.Pin dir,String census,PrivateKey writer)throws IOException{
        need(dir.sequence==previous.archive.sequence+1&&digest(census));
        byte[] raw=BundleWriteV2.wire(out->{
            out.writeUTF(context(scope));out.writeInt(dir.sequence);
            out.writeUTF(previous.commit);out.writeUTF(previous.archive.hash);out.writeUTF(dir.archiveDigest);
            out.writeUTF(dir.dirDigest);out.writeUTF(scope.legacy);out.writeUTF(census);
        });
        return BundleWriteV2.signFixture(raw,writer);
    }
    static Commit inspect(BundleWriteV2.Admission scope,Pin expected,byte[] wire,Pin previous,String expectedDirectory,
                          String expectedCensus)throws IOException{
        need(expected!=null&&expected.archive.sequence>0&&wire!=null&&wire.length<=CAP&&expected.commit.equals(hex(hash(wire))));
        byte[] raw=BundleReadV2.verify(wire,scope.author.signingKey);
        try(DataInputStream in=new DataInputStream(new ByteArrayInputStream(raw))){
            need(context(scope).equals(in.readUTF())&&in.readInt()==expected.archive.sequence);
            String base=in.readUTF(),previousContent=in.readUTF(),archive=in.readUTF(),directory=in.readUTF(),legacy=in.readUTF(),census=in.readUTF();
            need(expected.archive.hash.equals(archive)&&digest(directory)&&digest(census)&&scope.legacy.equals(legacy)&&
                (expected.archive.sequence==1?base.isEmpty()&&previousContent.isEmpty():digest(base)&&digest(previousContent))&&
                (previous==null||expected.archive.sequence==previous.archive.sequence+1&&previous.commit.equals(base)&&previous.archive.hash.equals(previousContent))&&
                (expectedDirectory==null||expectedDirectory.equals(directory))&&(expectedCensus==null||expectedCensus.equals(census))&&in.read()==-1);
            return new Commit(expected,directory,previousContent);
        }finally{Arrays.fill(raw,(byte)0);}
    }
    static Commit exact(BundleWriteV2.Admission scope,Pin expected,Reader source,BooleanSupplier live)throws IOException{
        admitted(scope,source,live);
        need(expected!=null&&expected.archive.sequence>0);
        byte[] bytes=source.get(key(scope,expected.commit),CAP);admitted(scope,source,live);
        return inspect(scope,expected,bytes,null,null,null);
    }
    static View openFixture(BundleWriteV2.Admission scope,Pin expected,Reader source,
                            byte[] recovery,BooleanSupplier live)throws IOException{
        Commit verified=exact(scope,expected,source,live);
        BooleanSupplier bound=bound(scope,source,live);
        BundleDirectoryV2.View directory=BundleDirectoryV2.openFixture(scope.roster,scope.author.device,
            verified.directory,source,recovery,bound);
        directory.requireArchiveLinks(verified.previousContent.isEmpty()?"":scope.prefix+"head/"+verified.previousContent,scope.legacy);
        guard(bound);return new View(scope,source,directory,bound);
    }
    static final class View {
        private final BundleWriteV2.Admission scope;
        private final Reader source;
        private final BundleDirectoryV2.View directory;
        private final BooleanSupplier lease;
        private View(BundleWriteV2.Admission scope,Reader source,BundleDirectoryV2.View directory,BooleanSupplier lease){
            this.scope=scope;this.source=source;this.directory=directory;this.lease=lease;
        }
        Optional<Selected> lookup(String file,byte[] recovery,BooleanSupplier live)throws IOException{
            BooleanSupplier bound=bound(scope,source,()->lease.getAsBoolean()&&live.getAsBoolean());
            Optional<BundleReadV2.Member> found=directory.lookup(file,source,recovery,bound);
            guard(bound);return found.map(member->new Selected(scope,source,member,bound));
        }
        void verifyEveryPage(byte[] recovery,BooleanSupplier live)throws IOException{
            directory.verifyEveryPage(source,recovery,bound(scope,source,()->lease.getAsBoolean()&&live.getAsBoolean()));
        }
    }
    static final class Selected {
        private final BundleWriteV2.Admission scope;
        private final Reader source;
        private final BundleReadV2.Member member;
        private final BooleanSupplier lease;
        private Selected(BundleWriteV2.Admission scope,Reader source,BundleReadV2.Member member,BooleanSupplier lease){
            this.scope=scope;this.source=source;this.member=member;this.lease=lease;
        }
        long size(){return member.size();}
        BundleReadV2.Session open(byte[] recovery,BooleanSupplier live)throws IOException{
            return member.open(recovery,source,bound(scope,source,()->lease.getAsBoolean()&&live.getAsBoolean()));
        }
    }
    private static BooleanSupplier bound(BundleWriteV2.Admission scope,Reader source,BooleanSupplier live){
        return ()->live.getAsBoolean()&&System.currentTimeMillis()<scope.expires&&scope.provider.equals(source.fixtureIdentity());
    }
    private static void admitted(BundleWriteV2.Admission scope,Reader source,BooleanSupplier live)throws IOException{
        need(scope!=null&&source!=null&&live!=null);
        guard(bound(scope,source,live));
    }
    private static boolean digest(String s){return s!=null&&s.matches("[0-9a-f]{64}");}
    private static void need(boolean ok)throws IOException{if(!ok)throw new IOException("Invalid composite bundle proof");}
}
