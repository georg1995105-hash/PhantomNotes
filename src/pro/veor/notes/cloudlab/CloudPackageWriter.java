package pro.veor.notes.cloudlab;

import java.io.*;
import java.nio.file.*;
import java.security.*;
import java.util.*;
import java.util.function.BooleanSupplier;
import static pro.veor.notes.cloudlab.CloudPackages.require;
import static pro.veor.notes.cloudlab.CloudIndex.guard;
import static pro.veor.notes.cloudlab.PackedFiles.*;

/** One bounded append inside the existing writer lease. Never starts another
 * worker, publishes a V1 head, or treats a successful child PUT as visibility. */
public final class CloudPackageWriter {
    private CloudPackageWriter(){}
    public interface Revision {String read(String id)throws IOException;}
    /** A potentially in-flight PUT cannot be fenced by one negative GET. */
    public static final class PendingPublication extends IOException {
        PendingPublication(){super("Previous package publication not confirmed");}
    }
    public static final class Result {
        public final CloudMixedHead.Checkpoint acknowledged;
        public final int checked,verified;
        public final boolean complete;
        Result(CloudMixedHead.Checkpoint head,int checked,int verified,boolean complete){
            this.acknowledged=head;this.checked=checked;this.verified=verified;this.complete=complete;
        }
    }
    private static BundleOpaqueTableV3.Metadata metadata(CloudBatch.FileEntry file)throws IOException{
        return new BundleOpaqueTableV3.Metadata(file.id,file.name,file.mime,file.path,file.date);
    }
    private static byte[] digest(PackedFiles.Source src,long size,BooleanSupplier live)throws IOException{
        MessageDigest sha=sha();
        for(long offset=0;offset<size;offset+=BLOCK){
            guard(live);int n=(int)Math.min(BLOCK,size-offset);
            byte[] data=src.read(offset,n);
            try{guard(live);require(data!=null&&data.length==n);sha.update(data);}
            finally{if(data!=null)Arrays.fill(data,(byte)0);}
        }
        guard(live);return sha.digest();
    }
    private static void match(CloudBatch.FileEntry f,String name,String mime,String path,long size,long date)throws IOException{
        require(f.name.equals(name)&&f.mime.equals(mime)&&f.path.equals(path)&&f.size==size&&f.date==date);
    }
    private static String cycle(String story,String previous,String legacy,List<CloudBatch.FileEntry> files)throws IOException{
        MessageDigest sha=sha();sha.update(text(story+"/"+previous+"/"+legacy+"/"));
        for(CloudBatch.FileEntry file:files){
            require(file!=null&&BundleOpaqueDirectoryV3.accepts(file.id)&&file.size>=0&&file.size<=FILE_MAX);
            CloudIndex.validateSource(file);sha.update(text(CloudBatch.identity(file)));
        }
        return hex(sha.digest());
    }
    private static String cycle(String story,String previous,String legacy,List<CloudBatch.FileEntry> files,
                                Revision version)throws IOException{
        MessageDigest sha=sha();sha.update(text(cycle(story,previous,legacy,files)));
        for(CloudBatch.FileEntry file:files)sha.update(text(version.read(file.id)));
        return hex(sha.digest());
    }
    private static PackedFiles.Source checkedSource(PackedFiles.Source source,String id,Revision revision)throws IOException{
        revision.read(id);
        return new PackedFiles.Source(){
            @Override public InputStream open()throws IOException{throw new IOException("Bounded reads only");}
            @Override public byte[] read(long offset,int count)throws IOException{
                revision.read(id);
                byte[] raw=source.read(offset,count);
                try{revision.read(id);return raw;}
                catch(IOException|RuntimeException changed){if(raw!=null)Arrays.fill(raw,(byte)0);throw changed;}
            }
        };
    }
    /** The caller already owns the exclusive shared ledger. Both the full
     * census and the consent/network/job lease are rechecked on every request. */
    public static Result step(Path writerDir,CloudPackages.Permit permit,CloudGrant.Verified grant,KeyPair signer,
                              byte[] recovery,CloudPackageTransport client,CloudLedger ledger,CloudIndex index,
                              PackedFiles oldPacks,CloudMilestones high,CloudMixedHead.Checkpoint floor,
                              List<CloudBatch.FileEntry> census,CloudWriter.Source source,Revision revision,
                              BooleanSupplier completeCensus,BooleanSupplier lease)throws IOException{
        require(permit!=null&&permit.canWrite()&&permit.mixedAllowed()&&grant!=null&&grant.providerManaged&&
            permit.author.equals(grant.member)&&grant.roster.members.containsKey(permit.author)&&signer!=null&&
            MessageDigest.isEqual(signer.getPublic().getEncoded(),grant.roster.members.get(permit.author).signingKey.getEncoded())&&
            ledger!=null&&client!=null&&index!=null&&oldPacks!=null&&high!=null&&floor!=null&&source!=null&&revision!=null&&
            census!=null&&census.size()<=CloudIndex.ROW_CAP&&completeCensus!=null&&lease!=null);
        BooleanSupplier live=()->lease.getAsBoolean()&&completeCensus.getAsBoolean();
        guard(live);
        String author=permit.author,vault=grant.roster.vault;
        Map<String,String> stamps=new HashMap<>();
        Revision version=id->{
            guard(live);String now=revision.read(id);guard(live);
            require(now!=null&&now.matches("[0-9a-f]{64}"));
            String first=stamps.putIfAbsent(id,now);
            require(first==null||first.equals(now));return now;
        };
        CloudWriter.Source originals=id->checkedSource(source.open(id),id,version);
        CloudOutbox v1=new CloudOutbox(writerDir,vault,author,recovery);
        require(!v1.has("cursor")); // do not abandon a previously admitted V1 transaction
        List<CloudBatch.FileEntry> ordered=new ArrayList<>(census);
        ordered.sort(Comparator.comparing(f->f.id));
        for(int i=1;i<ordered.size();i++)require(!ordered.get(i-1).id.equals(ordered.get(i).id));
        CloudIndex.Head frozen=index.recoverOwn(author,signer,high.get(author),live);
        if(frozen!=null)high.acceptHead(grant.roster,frozen);
        String legacy=frozen==null?"":frozen.object;
        CloudMixedProjection.Legacy exact=(id,key)->require(author.equals(id)&&legacy.equals(key));
        CloudMixedProjection view=CloudMixedProjection.latest(permit,grant,floor,client,recovery,exact,live);
        if(view.more)return new Result(view.head,0,view.rows.size(),false);
        CloudMixedHead.State prior=view.head.sequence==0?null:CloudMixedHead.open(permit,grant,view.head,client,recovery);
        require(prior==null||legacy.equals(prior.legacy));
        String story=prior==null?hex(hash(text("mixed-story/"+vault+"/"+author+"/"+grant.roster.fingerprint+"/"+legacy))):prior.story;
        String authority=story+"/"+HfScope.origin(permit.provider.namespace)+grant.bucket+"/"+
            CloudGrant.fingerprint(grant.owner)+"/"+grant.roster.fingerprint+"/"+author;
        String censusId=cycle(authority,grant.roster.fingerprint,legacy,ordered);
        Path root=writerDir.resolve("package-v3");
        CloudOutbox journal=new CloudOutbox(root,vault,author,recovery);
        // Unknown head outcome: no different publication can occupy that sequence.
        Pending priorWrite=pending(journal);
        if(priorWrite!=null){
            if(priorWrite.sequence==view.head.sequence){
                require(view.head.digest.equals(hex(hash(priorWrite.wire))));
                guard(live);
                return new Result(view.head,0,view.rows.size(),false);
            }
            require(priorWrite.sequence==view.head.sequence+1);
        }
        Map<String,CloudIndex.Row> legacyRows=new HashMap<>();
        if(frozen!=null)for(CloudIndex.Row row:frozen.rows)legacyRows.put(row.id,row);
        Map<String,CloudMixedProjection.Row> shared=new HashMap<>();
        for(CloudMixedProjection.Row row:view.rows)require(!legacyRows.containsKey(row.id)&&shared.put(row.id,row)==null);
        CloudPackageLargeStore direct=new CloudPackageLargeStore(permit,grant,client,recovery,ledger);
        Map<String,CloudIndex.Row> directRows=new TreeMap<>();
        if(prior!=null&&prior.largeSequence>0){
            CloudIndex.Head historical=direct.read(prior.largeSequence,prior.largeDigest,live);
            for(CloudIndex.Row row:historical.rows)directRows.put(row.id,row);
        }
        List<CloudBatch.FileEntry> fresh=new ArrayList<>();
        try(CloudPackageChecks checks=new CloudPackageChecks(journal,signer,censusId)){
            for(int ordinal=0;ordinal<ordered.size();ordinal++){
                guard(live);CloudBatch.FileEntry f=ordered.get(ordinal);
                CloudIndex.Row before=legacyRows.get(f.id);CloudMixedProjection.Row present=shared.get(f.id);
                if(before==null&&present==null){fresh.add(f);continue;}
                String content;
                if(before!=null){
                    match(f,before.name,before.mime,before.path,before.size,before.date);
                    content="legacy/"+before.descriptor;
                }else{
                    match(f,present.name,present.mime,present.path,present.size,present.date);
                    byte[] proof=present.expectedHash();
                    if(proof==null)require(directRows.containsKey(f.id));
                    content=proof!=null?"package/"+hex(proof):"direct/"+directRows.get(f.id).descriptor;
                }
                byte[] stamp=hash(text(CloudBatch.identity(f)+"/"+version.read(f.id)+"/"+content));
                if(checks.known(ordinal,stamp))continue;
                byte[] expected;
                if(before!=null){
                    byte[] raw=index.readDescriptor(before,live);
                    try{expected=oldPacks.decode(raw).expectedHash();}finally{Arrays.fill(raw,(byte)0);}
                }else{
                    expected=present.expectedHash();
                    if(expected==null)expected=direct.file(directRows.get(f.id),live).expectedHash();
                }
                checks.verify(ordinal,stamp,expected,originals.open(f.id),f.size,live);
            }
        }
        int checked=ordered.size()-fresh.size(),verified=view.rows.size()+legacyRows.size();
        guard(live);
        List<CloudBatch.FileEntry> candidates=fresh;
        if(priorWrite!=null){
            List<CloudBatch.FileEntry> selected=new ArrayList<>();
            for(CloudBatch.FileEntry f:fresh)if(priorWrite.ids.contains(f.id))selected.add(f);
            if(selected.size()==priorWrite.ids.size()&&cycle(authority,view.head.digest,legacy,selected,version).equals(priorWrite.cycle)){
                candidates=selected; // unrelated additions can wait for the following append
            }else{
                // A missing LIST entry or even a scoped 404 cannot fence
                // an earlier PUT. Never sign a conflicting root at this sequence.
                guard(live);CloudPackages.Address target=permit.head(priorWrite.sequence,hex(hash(priorWrite.wire)));
                byte[] accepted=client.readStored(target,priorWrite.wire.length);
                if(accepted!=null||priorWrite.attempted)throw new PendingPublication();
                // Only a durably never-dispatched candidate, also absent by
                // direct GET, may be superseded. No ledger charges are released.
                guard(live);journal.save("item-"+target.digest,priorWrite.record(false));
                journal.remove("pending");priorWrite=null;
            }
        }
        if(fresh.isEmpty()){
            CloudPackageChecks.complete(journal);
            return new Result(view.head,checked,verified,true);
        }
        require(verified+fresh.size()<=CloudIndex.ROW_CAP&&view.head.sequence<Long.MAX_VALUE);
        CloudPackageStore history=new CloudPackageStore(permit,CloudPackages.Format.GROUPED,client,null);
        BundleOpaqueDirectoryV3.Pin grouped=prior==null?null:prior.grouped;
        BundleOpaqueTableV3.ActiveView previous=grouped==null?null:BundleOpaqueTableV3.openFixture(
            grant.roster,author,grouped,legacy,history.backend(),history,recovery,live);
        BundleSegmentedV3.Snapshot segmented=BundleSegmentedV3.retained(prior);
        CloudMixedHead.Checkpoint large=new CloudMixedHead.Checkpoint(prior==null?0:prior.largeSequence,prior==null?"":prior.largeDigest);
        // Encrypted direct pages are also the overflow route when a small
        // directory is full. There is no 32 MiB/128-file catalogue cut-off.
        List<CloudBatch.FileEntry> group=new ArrayList<>();
        int room=BundleOpaqueTableV3.GROUP,doc=BundleOpaqueTableV3.DOC-2048;
        boolean canGroup=previous==null||previous.tableCount()<256;
        CloudBatch.FileEntry middle=null,big=null;
        for(CloudBatch.FileEntry f:candidates){
            BundleOpaqueTableV3.Metadata shortForm;
            try{shortForm=metadata(f);}
            catch(IOException unsupported){if(big==null)big=f;continue;} // DIRECT preserves the original V1-safe strings
            if(canGroup&&f.size>0&&f.size<=BundleOpaqueTableV3.FRAME){
                int fee=PackageWire.wire(shortForm::write).length+96;
                if(group.size()<24&&f.size+16<=room&&fee<=doc){group.add(f);room-=f.size+16;doc-=fee;}
            }else if(f.size<=4L*BLOCK&&(segmented==null||segmented.members.size()<128)){
                if(middle==null)middle=f;
            }else if(big==null)big=f;
        }
        // The first verified group must be usable without waiting for a
        // new large original to finish all of its bounded upload waves.
        if(view.head.sequence==0&&!group.isEmpty()){middle=null;big=null;}
        Set<String> selectedIds=new TreeSet<>();
        if(big!=null)selectedIds.add(big.id);
        if(middle!=null)selectedIds.add(middle.id);
        for(CloudBatch.FileEntry file:group)selectedIds.add(file.id);
        List<CloudBatch.FileEntry> chosen=new ArrayList<>();
        for(CloudBatch.FileEntry f:candidates)if(selectedIds.contains(f.id))chosen.add(f);
        String cycle=cycle(authority,view.head.digest,legacy,chosen,version);
        require(priorWrite==null||priorWrite.ids.equals(selectedIds)&&priorWrite.cycle.equals(cycle));
        Path dir=root.resolve(cycle);
        CloudOutbox staged=new CloudOutbox(dir,vault,author,recovery);
        CloudPackageStore h=new CloudPackageStore(permit,CloudPackages.Format.GROUPED,client,null,staged);
        CloudPackageStore i=new CloudPackageStore(permit,CloudPackages.Format.SEGMENTED,client,null,staged);
        int added=0;
        if(big!=null){
            CloudBatch batch=direct.transaction(new CloudOutbox(dir.resolve("direct"),vault,author,recovery),signer);
            CloudIndex.Row actual=batch.completed(big.id,live);
            if(actual==null)actual=batch.item(big,originals.open(big.id),8,live);
            if(actual==null){guard(live);return new Result(view.head,checked,verified,false);}
            match(big,actual.name,actual.mime,actual.path,actual.size,actual.date);
            require(directRows.put(actual.id,actual)==null);
            List<CloudIndex.Row> rows=new ArrayList<>(directRows.values());
            large=direct.stage(batch,Math.addExact(large.sequence,1),rows,live);added++;
        }
        if(middle!=null){
            BundleSegmentedV3.Scope scope=new BundleSegmentedV3.Scope(grant.roster,author,story,legacy,i.backend(),i.fixtureIdentity());
            BundleSegmentedV3.Produced receipt=segment(dir,cycle,staged,middle,originals.open(middle.id),scope,
                i,ledger,recovery,signer.getPrivate(),live);
            if(receipt==null){guard(live);return new Result(view.head,checked,verified,false);}
            segmented=BundleSegmentedV3.append(scope,prior,Collections.singletonList(receipt),i,recovery,signer.getPrivate(),live);added++;
        }
        if(!group.isEmpty()){
            List<BundleOpaqueTableV3.Input> inputs=new ArrayList<>();
            try{
                for(CloudBatch.FileEntry f:group){
                    guard(live);byte[] plain=originals.open(f.id).read(0,(int)f.size);
                    try{require(plain!=null&&plain.length==f.size);inputs.add(new BundleOpaqueTableV3.Input(metadata(f),plain));}
                    finally{if(plain!=null)Arrays.fill(plain,(byte)0);}
                }
                BundleOpaqueTableV3.AcceptedTable accepted=BundleOpaqueTableV3.putFixture(
                    grant.roster,author,story,inputs,h,signer.getPrivate(),recovery,live);
                if(grouped!=null)previous=BundleOpaqueTableV3.openFixture(
                    grant.roster,author,grouped,legacy,h.backend(),h,recovery,live);
                grouped=BundleOpaqueTableV3.append(grant.roster,author,story,legacy,previous,
                    Collections.singletonList(accepted),h,signer.getPrivate(),recovery,live);added+=group.size();
            }finally{for(BundleOpaqueTableV3.Input input:inputs)Arrays.fill(input.clear,(byte)0);}
        }
        require(added>0);guard(live);
        long seq=view.head.sequence+1;
        String shape=shape(grouped,segmented,large);
        Pending candidate=priorWrite;
        if(candidate==null){
            CloudMixedHead.Sealed sealed=CloudMixedHead.seal(permit,grant,seq,view.head.digest,legacy,story,
                grouped,segmented,large.sequence,large.digest,recovery,signer.getPrivate());
            candidate=new Pending(cycle,shape,seq,sealed.wire,selectedIds,false);
            guard(live);journal.save("pending",candidate.record(false));
        }
        require(candidate.shape.equals(shape));
        String digest=hex(hash(candidate.wire));guard(live);
        for(String id:candidate.ids)version.read(id);
        // Persist uncertainty BEFORE any possible network write; after this
        // point a retry can publish only these exact bytes for this sequence.
        if(!candidate.attempted)journal.save("pending",candidate.record(true));
        guard(live);client.admit(permit.head(seq,digest),candidate.wire);guard(live);
        CloudMixedProjection confirmed=CloudMixedProjection.latest(permit,grant,view.head,client,recovery,exact,live);
        require(confirmed.head.sequence==seq&&confirmed.head.digest.equals(digest)&&confirmed.rows.size()==view.rows.size()+added);
        guard(live);if(added==fresh.size())CloudPackageChecks.complete(journal);
        return new Result(confirmed.head,checked+added,verified+added,added==fresh.size());
    }

    /** Called only after the device's monotonic floor is durable. */
    public static void finish(Path writerDir,CloudGrant.Verified grant,byte[] recovery,CloudMixedHead.Checkpoint ack)throws IOException{
        Path root=writerDir.resolve("package-v3");
        CloudOutbox journal=new CloudOutbox(root,grant.roster.vault,grant.member,recovery);
        Pending pending=pending(journal);
        if(pending!=null&&ack.sequence==pending.sequence&&ack.digest.equals(hex(hash(pending.wire)))){
            journal.remove("pending");cleanup(root.resolve(pending.cycle));
        }
    }
    private static BundleSegmentedV3.Produced segment(Path dir,String cycle,CloudOutbox outbox,CloudBatch.FileEntry file,
            PackedFiles.Source source,BundleSegmentedV3.Scope scope,CloudPackageStore store,CloudLedger ledger,
            byte[] recovery,PrivateKey writer,BooleanSupplier live)throws IOException{
        Path item=dir.resolve("segment.bin");
        BundleBodyOutboxV3.Slot slot=new BundleBodyOutboxV3.Slot(cycle,file.id);
        byte[] key=outbox.load("scan");
        if(key==null){
            require(Files.notExists(item));key=new byte[32];new SecureRandom().nextBytes(key);outbox.save("scan",key);
        }
        // cycle already commits to the complete mixed predecessor, including
        // its H pin. A segmented-only store must never resolve H addresses.
        try{
            if(Files.notExists(item))BundleBodyOutboxV3.prepare(item,scope,null,slot,metadata(file),file.size,
                digest(source,file.size,live),source::read,store,recovery,key,writer,live);
            BundleBodyOutboxV3.Wave wave=BundleBodyOutboxV3.step(item,scope,null,slot,source::read,store,ledger,8,
                8*BundleSegmentedV3.GROUP,recovery,key,writer,live);
            return wave.complete?BundleBodyOutboxV3.receipt(item,scope,null,slot,store,recovery,key,live):null;
        }finally{Arrays.fill(key,(byte)0);}
    }
    private static String shape(BundleOpaqueDirectoryV3.Pin h,BundleSegmentedV3.Snapshot i,CloudMixedHead.Checkpoint big){
        return hex(hash(text((h==null?"":h.archive+h.root)+"/"+(i==null?"":i.index.root)+"/"+big.sequence+"/"+big.digest)));
    }
    private static final class Pending {
        final String cycle,shape;final long sequence;final byte[] wire;
        final Set<String> ids;final boolean attempted;
        Pending(String cycle,String shape,long sequence,byte[] wire,Set<String> ids,boolean attempted){
            this.cycle=cycle;this.shape=shape;this.sequence=sequence;this.wire=wire;this.ids=ids;this.attempted=attempted;
        }
        byte[] record(boolean dispatched)throws IOException{
            return PackageWire.wire(out->{
                out.writeUTF(cycle);out.writeUTF(shape);out.writeLong(sequence);
                out.writeInt(ids.size());for(String id:ids)out.writeUTF(id);out.writeBoolean(dispatched);out.write(wire);
            });
        }
    }
    private static Pending pending(CloudOutbox journal)throws IOException{
        byte[] data=journal.load("pending");if(data==null)return null;
        try(DataInputStream in=new DataInputStream(new ByteArrayInputStream(data))){
            String cycle=in.readUTF(),shape=in.readUTF();long seq=in.readLong();
            int count=in.readInt();require(count>0&&count<=26);Set<String> ids=new TreeSet<>();
            for(int i=0;i<count;i++){String id=in.readUTF();require(BundleOpaqueDirectoryV3.accepts(id)&&ids.add(id));}
            require(cycle.matches("[0-9a-f]{64}")&&shape.matches("[0-9a-f]{64}")&&seq>0&&in.available()>28&&in.available()<=32769);
            int dispatched=in.readUnsignedByte();require(dispatched<=1);
            byte[] wire=new byte[in.available()];in.readFully(wire);return new Pending(cycle,shape,seq,wire,ids,dispatched==1);
        }
    }
    private static void cleanup(Path dir){
        // Only our committed, app-private job files, never original media.
        for(Path folder:Arrays.asList(dir.resolve("direct"),dir)){
            if(!Files.isDirectory(folder,LinkOption.NOFOLLOW_LINKS))continue;
            try(DirectoryStream<Path> entries=Files.newDirectoryStream(folder)){
                for(Path f:entries)if(Files.isRegularFile(f,LinkOption.NOFOLLOW_LINKS))Files.deleteIfExists(f);
            }catch(IOException ignored){}
            try{Files.deleteIfExists(folder);}catch(IOException ignored){}
        }
    }
}
