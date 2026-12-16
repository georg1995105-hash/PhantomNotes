package pro.veor.notes.cloudlab;

import java.io.IOException;
import java.security.MessageDigest;
import java.util.*;
import java.util.function.BooleanSupplier;
import static pro.veor.notes.cloudlab.CloudPackages.require;

/** Cold authenticated projection of a single accepted compound. Data stays
 * encrypted and on-demand; listing never loads whole payload PACK objects. */
public final class CloudMixedProjection {
    public interface Legacy {void verify(String author,String exact)throws IOException;}
    public interface FrameConnection {CloudPackageTransport open(BooleanSupplier guard)throws IOException;}
    public interface Session extends AutoCloseable {
        byte[] read(long offset,int length)throws IOException;
        byte[] expectedHash()throws IOException;
        @Override void close();
    }
    public static final class Row {
        public final String author,id,name,mime,path;
        public final long size,date;
        final boolean grouped;
        private final byte[] hash;
        private final CloudIndex.Row direct;
        private final long directSequence;
        private final String directDigest;
        private Row(String author,String id,String name,String mime,String path,long size,long date,boolean grouped,byte[] hash){
            this.author=author;this.id=id;this.name=name;this.mime=mime;this.path=path;this.size=size;this.date=date;this.grouped=grouped;
            this.hash=hash.clone();direct=null;directSequence=0;directDigest="";
        }
        private Row(String author,CloudMixedHead.State enclosing,CloudIndex.Row direct){
            this.author=author;this.id=direct.id;this.name=direct.name;this.mime=direct.mime;this.path=direct.path;this.size=direct.size;this.date=direct.date;
            grouped=false;this.direct=direct;directSequence=enclosing.largeSequence;directDigest=enclosing.largeDigest;hash=null;
        }
        public byte[] expectedHash(){return hash==null?null:hash.clone();}
    }
    public final CloudMixedHead.Checkpoint head;
    public final List<Row> rows;
    public final boolean more;
    private CloudMixedProjection(CloudMixedHead.Checkpoint head,List<Row> rows,boolean more){
        this.head=head;this.rows=Collections.unmodifiableList(rows);this.more=more;
    }

    private static BundleOpaqueTableV3.ActiveView grouped(CloudMixedHead.State state,CloudGrant.Verified trust,CloudPackageStore store,
                                                         byte[] key,BooleanSupplier live)throws IOException{
        require(state.grouped!=null);
        return BundleOpaqueTableV3.openFixture(trust.roster,store.permit.author,state.grouped,state.legacy,store.backend(),store,key,live);
    }
    private static BundleSegmentedV3.View segmented(CloudMixedHead.State state,CloudGrant.Verified trust,CloudPackageStore store,
                                                   byte[] key,BooleanSupplier live)throws IOException{
        require(state.segmented!=null);
        BundleSegmentedV3.Scope scope=new BundleSegmentedV3.Scope(trust.roster,store.permit.author,state.story,state.legacy,
            store.backend(),store.fixtureIdentity());
        return BundleSegmentedV3.open(scope,state.segmented,state.members,store,key,live);
    }
    public static CloudMixedProjection latest(CloudPackages.Permit permit,CloudGrant.Verified trust,CloudMixedHead.Checkpoint floor,
                                              CloudPackageTransport client,byte[] key,Legacy legacy,BooleanSupplier live)throws IOException{
        require(permit.mixedAllowed()&&legacy!=null&&live!=null);
        CloudIndex.guard(live);
        CloudPackageStore shortFiles=new CloudPackageStore(permit,CloudPackages.Format.GROUPED,client,null);
        CloudPackageStore longFiles=new CloudPackageStore(permit,CloudPackages.Format.SEGMENTED,client,null);
        CloudPackageLargeStore largeFiles=new CloudPackageLargeStore(permit,trust,client,key);
        CloudMixedHead.Scan window=CloudMixedHead.scan(permit,trust,floor,client,key,(old,next)->{
            if(old.grouped!=null){
                require(next.grouped!=null);
                if(!old.grouped.root.equals(next.grouped.root)||!old.grouped.archive.equals(next.grouped.archive)){
                    Map<String,BundleOpaqueDirectoryV3.Locator> existing=new HashMap<>();
                    for(BundleOpaqueDirectoryV3.Locator row:grouped(old,trust,shortFiles,key,live).rows(key,live))
                        require(existing.put(row.id,row)==null);
                    for(BundleOpaqueDirectoryV3.Locator row:grouped(next,trust,shortFiles,key,live).rows(key,live)){
                        BundleOpaqueDirectoryV3.Locator former=existing.remove(row.id);
                        if(former!=null)require(row.table.equals(former.table)&&row.ordinal==former.ordinal&&row.size==former.size&&
                            MessageDigest.isEqual(row.expectedHash(),former.expectedHash()));
                    }
                    require(existing.isEmpty()); // Never infer deletion or replacement from equal H row counts.
                }
            }
            if(old.largeSequence>0&&old.largeSequence!=next.largeSequence){
                CloudIndex.Head before=largeFiles.read(old.largeSequence,old.largeDigest,live);
                CloudIndex.Head after=largeFiles.read(next.largeSequence,next.largeDigest,live);
                require(before!=null&&after!=null);
                Map<String,CloudIndex.Row> previous=new HashMap<>();
                for(CloudIndex.Row row:before.rows)require(previous.put(row.id,row)==null);
                for(CloudIndex.Row row:after.rows){
                    CloudIndex.Row same=previous.remove(row.id);
                    if(same!=null)require(row.size==same.size&&row.date==same.date&&row.name.equals(same.name)&&
                        row.mime.equals(same.mime)&&row.path.equals(same.path)&&row.descriptor.equals(same.descriptor));
                }
                require(previous.isEmpty());
            }
        });
        CloudMixedHead.State state=window.newest;
        if(state==null){require(floor.sequence==0&&!window.more);return new CloudMixedProjection(floor,Collections.emptyList(),false);}
        legacy.verify(permit.author,state.legacy);
        List<Row> out=new ArrayList<>();Set<String> ids=new HashSet<>();
        if(state.grouped!=null)
            for(BundleOpaqueTableV3.Member row:grouped(state,trust,shortFiles,key,live).members(key,live)){
                require(ids.add(row.id())&&out.size()<50_000);
                out.add(new Row(permit.author,row.id(),row.name(),row.mime(),row.path(),row.size(),row.modified(),true,row.expectedHash()));
            }
        if(state.segmented!=null){
            BundleSegmentedV3.View view=segmented(state,trust,longFiles,key,live);
            for(BundleSegmentedV3.Member row:view.members(key,live)){
                BundleOpaqueTableV3.Metadata m=row.metadata;
                require(ids.add(m.id)&&out.size()<50_000);
                out.add(new Row(permit.author,m.id,m.name,m.mime,m.path,row.size,m.modified,false,row.expectedHash()));
            }
        }
        if(state.largeSequence>0){
            CloudIndex.Head exact=largeFiles.read(state.largeSequence,state.largeDigest,live);
            require(exact!=null);
            for(CloudIndex.Row row:exact.rows){
                require(ids.add(row.id)&&out.size()<50_000);
                out.add(new Row(permit.author,state,row));
            }
        }
        CloudIndex.guard(live);return new CloudMixedProjection(state.pin,out,window.more);
    }

    /** Independent playback lease on the exact accepted head and selected row.
     * Invalid/canceled V3 content is never routed to an older V1 copy. */
    public static Session open(CloudPackages.Permit permit,CloudGrant.Verified trust,CloudMixedHead.Checkpoint head,Row selected,
                               CloudPackageTransport metadata,FrameConnection frames,byte[] recovery,BooleanSupplier live)throws IOException{
        require(permit!=null&&selected!=null&&permit.author.equals(selected.author)&&frames!=null&&live!=null);
        CloudIndex.guard(live);
        CloudMixedHead.State exact=CloudMixedHead.open(permit,trust,head,metadata,recovery);
        if(selected.direct!=null){
            require(selected.directSequence==exact.largeSequence&&selected.directDigest.equals(exact.largeDigest));
            // The Row was minted only when the exact detached signed index
            // was projected. Re-read its bounded descriptor, never all rows
            // or an unrelated V1 object, for each playback session.
            CloudPackageLargeStore direct=new CloudPackageLargeStore(permit,trust,metadata,recovery);
            PackedFiles.FileVersion file=direct.file(selected.direct,live);
            return new Session(){
                public byte[] read(long offset,int length)throws IOException{return direct.packs.read(file,offset,length,live);}
                public byte[] expectedHash()throws IOException{
                    CloudIndex.guard(live);byte[] proof=file.expectedHash();CloudIndex.guard(live);return proof;
                }
                public void close(){metadata.close();}
            };
        }
        CloudPackageStore store=new CloudPackageStore(permit,selected.grouped?CloudPackages.Format.GROUPED:CloudPackages.Format.SEGMENTED,
            metadata,frames::open);
        if(selected.grouped){
            BundleOpaqueTableV3.Member member=grouped(exact,trust,store,recovery,live).lookup(selected.id,recovery,live)
                .orElseThrow(()->new IOException("Missing verified grouped file"));
            require(member.size()==selected.size&&MessageDigest.isEqual(member.expectedHash(),selected.hash));
            BundleOpaqueTableV3.Session open=member.open(recovery,live);
            return new Session(){
                public byte[] read(long offset,int length)throws IOException{return open.read(offset,length);}
                public byte[] expectedHash()throws IOException{return member.expectedHash();}
                public void close(){open.close();}
            };
        }
        BundleSegmentedV3.Member member=segmented(exact,trust,store,recovery,live).lookup(selected.id,recovery,live)
            .orElseThrow(()->new IOException("Missing verified segmented file"));
        require(member.size==selected.size&&MessageDigest.isEqual(member.expectedHash(),selected.hash));
        BundleSegmentedV3.Session open=member.open(recovery,live);
        return new Session(){
            public byte[] read(long offset,int length)throws IOException{return open.read(offset,length);}
            public byte[] expectedHash()throws IOException{return member.expectedHash();}
            public void close(){open.close();}
        };
    }
}
