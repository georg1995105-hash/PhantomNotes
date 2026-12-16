package pro.veor.notes;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.Network;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.function.BooleanSupplier;
import pro.veor.notes.cloudlab.*;

/** Real Android reader + job boundary. A profile saved on a device doesn't
 * enable writes. Provider validation and isolated protected writer are a
 * release gate, not a setting a user/malformed invite can bypass. */
final class SpaceCloudEngine implements SpaceCloudRuntime.Backend {
    private static final SpaceCloudEngine ENGINE=new SpaceCloudEngine();
    private static final Object INDEX_LEASE=new Object();
    /** Same single process lease for synchronization and explicit package transitions. */
    static Object packageTransitionLease(){return INDEX_LEASE;}
    // The failed previous storage provider stays disabled. On HF a device-bound
    // grant + independently signed per-credential proof are required even to read.
    private static final boolean PROVIDER_ACCEPTED=false;
    static void bootstrap(){SpaceCloudRuntime.install(ENGINE);}
    static boolean providerAccepted(){return SpaceCloudEvidence.configured();}
    private static boolean accepted(SpaceCloudRuntime.Profile p){
        return p.hf.isEmpty()?PROVIDER_ACCEPTED:providerAccepted()&&p.accessKey.startsWith("HFAK");
    }
    private static SpaceCloudRuntime.Blocked trust(){return new SpaceCloudRuntime.Blocked(SpaceCloudRuntime.Blocked.Reason.TRUST);}
    private static SpaceCloudRuntime.Blocked access(){return new SpaceCloudRuntime.Blocked(SpaceCloudRuntime.Blocked.Reason.ACCESS);}
    private static CloudTransport transport(SpaceCloudRuntime.Profile p,Network n,BooleanSupplier active)throws IOException {
        return transport(p,n,active,null,()->false);
    }
    private static CloudTransport transport(SpaceCloudRuntime.Profile p,Network n,BooleanSupplier active,
                                            CloudLedger quota,BooleanSupplier mayWrite)throws IOException {
        if(!accepted(p))throw trust();
        if(n==null)throw new IOException("No assigned network");
        return new CloudTransport(p.hf,p.bucket,p.vaultId,p.accessKey,p.secret,quota,active,mayWrite,
            n.getSocketFactory(),name->Arrays.asList(n.getAllByName(name)));
    }
    /** New-format job reader: the already verified per-author permit stays
     * the same for each typed reference. Existing cards never select it. */
    private static PackageProjection openPackageProjection(SpaceCloudRuntime.Profile p,SpaceCloudRuntime.Cancel cancel,
                                                           CloudPackages.Permit access,BooleanSupplier current)throws IOException{
        Network route=cancel.network;
        if(route==null)throw trust();
        CloudPackageTransport reader=CloudPackageTransport.connect(access,p.accessKey,p.secret,route.getSocketFactory(),
            name->Arrays.asList(route.getAllByName(name)),null,current,()->false);
        Runnable unwatch=cancel.watch(reader::close);
        if(!current.getAsBoolean()){unwatch.run();reader.close();throw new InterruptedIOException("Cloud work paused");}
        return new PackageProjection(access,reader,unwatch);
    }
    static final class PackageProjection implements AutoCloseable {
        final CloudPackages.Permit permit;
        final CloudPackageTransport transport;
        private final Runnable unwatch;
        private PackageProjection(CloudPackages.Permit permit,CloudPackageTransport transport,Runnable unwatch){
            this.permit=permit;this.transport=transport;this.unwatch=unwatch;
        }
        @Override public void close(){try{transport.close();}finally{unwatch.run();}}
    }

    private static void valid(SpaceCloudRuntime.Cancel c,SpaceCloudRuntime.Profile p,SpaceCloudOwnership.Trust trust)throws IOException{
        c.throwIfCancelled();
        if(!accepted(p)||!SpaceCloudEvidence.configured()||System.currentTimeMillis()>=trust.grant.expiresAt||
           System.currentTimeMillis()>=p.expiresAt)throw trust();
    }
    private static final long VIEW_REFRESH_NANOS=java.util.concurrent.TimeUnit.MINUTES.toNanos(10);
    private static final long HTTPS_MARGIN=java.util.concurrent.TimeUnit.SECONDS.toNanos(50);
    // Groups of up to 8 MiB, processed serially. The softer time budget can
    // still yield before reaching this per-file, per-phase work limit.
    private static final int WRITER_PACKS_PER_PHASE=8;
    private static SpaceCloudRuntime.Plan recentView;
    private static String viewScope="";
    private static long viewAt;
    @Override public SpaceCloudRuntime.Plan inspect(Context app,SpaceCloudRuntime.Profile profile,
                                                    SpaceCloudRuntime.Cancel cancel)throws IOException{
        SpaceCloudOwnership.Trust binding=SpaceCloudOwnership.read(app,profile);
        valid(cancel,profile,binding);
        CloudAdmission.Proof proof=SpaceCloudEvidence.read(app,profile,binding);
        if(SpacePackageEvidence.armed(app,profile))SpacePackageEvidence.read(app,profile,binding,proof);
        SpaceHub hub=SpaceHub.get(app);
        SpaceHub.Census draft=null;
        if(profile.writer){try{draft=hub.cloudCensus();}catch(IOException incomplete){/* read can still be checked */}}
        long[] signedBytes={0};
        SpaceCloudRuntime.Plan view=readCatalog(app,profile,cancel,binding,proof,false,()->true,signedBytes);
        if(!profile.writer)return view;
        List<Long> files=new ArrayList<>();
        if(draft!=null)for(SpaceFile f:draft.files)files.add(f.size);
        CloudRoster.Member allocation=binding.grant.roster.members.get(hub.self());
        boolean complete=draft!=null&&hub.cloudCensusCurrent(draft);
        CloudAdmission.Plan admission=CloudAdmission.estimateEnrolled(proof,complete,files,view.verified,signedBytes[0],
            allocation==null?0:allocation.reservedBytes,allocation==null?-1:
                previousReservations(app,profile,hub.self(),allocation.reservedBytes),
            binding.grant.roster.limit,System.currentTimeMillis());
        return new SpaceCloudRuntime.Plan(files.size(),admission.originalBytes,view.remoteBytes,view.verified,admission);
    }
    private static long previousReservations(Context app,SpaceCloudRuntime.Profile p,String author,long cap){
        File vault=SpaceCloudOwnership.folder(app,p.vaultId);
        File ledger=new File(new File(vault,"writer-"+author),"budget-v1.log");
        try{
            if(!ledger.isFile())return SpaceCloudOwnership.ledgerInitPermitted(p.vaultId,author)?0:-1;
            try(CloudLedger known=new CloudLedger(ledger,cap,false)){return known.accounted();}
        }catch(IOException unavailable){return -1;}
    }
    @Override public SpaceCloudRuntime.Result sync(Context app,SpaceCloudRuntime.Profile profile,SpaceCloudRuntime.Cancel cancel,
                                                  boolean mayUpload,long budgetNanos)throws IOException{
        final long started=System.nanoTime();
        SpaceCloudOwnership.Trust binding=SpaceCloudOwnership.read(app,profile);
        valid(cancel,profile,binding);
        CloudAdmission.Proof proof=SpaceCloudEvidence.read(app,profile,binding);
        if(profile.writer&&!SpaceCloudBootstrap.writerAllowed(app))throw trust();
        boolean writes=profile.writer&&mayUpload&&profile.maxBytes>0;
        CloudRoster.Member allocation=binding.grant.roster.members.get(SpaceHub.get(app).self());
        if(writes&&(allocation==null||!SpaceCloudConfig.writerApproved(SpaceCloudConfig.state(app),
                profile.generation,profile.maxBytes,allocation.reservedBytes,proof,System.currentTimeMillis())))
            return new SpaceCloudRuntime.Result(SpaceCloudRuntime.Outcome.BLOCKED,null);
        // Bound catalogue reads before the platform closes the socket. On a
        // cold continuation they recover verified pages but not trust/consent.
        BooleanSupplier time=()->System.nanoTime()-started<budgetNanos-HTTPS_MARGIN;
        SpaceCloudRuntime.Plan view;
        cancel.phase(SpaceCloudRuntime.WaitReason.CATALOG);
        synchronized(INDEX_LEASE){
            String key=profile.generation+"/"+binding.generation+"/"+binding.group+"/"+proof.identity;
            if(SpacePackageEvidence.armed(app,profile)){
                SpacePackageEvidence.Admission admitted=SpacePackageEvidence.read(app,profile,binding,proof);
                admitted=SpaceCloudPackageRenewal.maybe(app,profile,binding,proof,admitted,cancel,time);
                key+="/packages/"+admitted.revision;
            }
            // Each writer also reads the authorized shared catalogue. Reuse its
            // latest completed projection on queued write continuations, rather
            // than downloading all pages before every single 8 MiB pack.
            if(cancel.refreshCatalog()||!key.equals(viewScope)||recentView==null||System.nanoTime()-viewAt>=VIEW_REFRESH_NANOS){
                SpaceCloudRuntime.Plan loaded=readCatalog(app,profile,cancel,binding,proof,true,time,null);
                if(loaded==null)return new SpaceCloudRuntime.Result(SpaceCloudRuntime.Outcome.CONTINUE,null);
                recentView=loaded;viewScope=key;viewAt=System.nanoTime();
            }else if(proof.providerManaged){
                // Fresh projections (including staged reads) always perform
                // a signed LIST per writer. A cached view is NOT authorization.
                if(!time.getAsBoolean())return new SpaceCloudRuntime.Result(SpaceCloudRuntime.Outcome.CONTINUE,null);
                reauthorize(app,profile,binding,cancel);
            }
            view=recentView;
            if(view.packageMore)recentView=null;
        }
        if(view.packageMore)return new SpaceCloudRuntime.Result(SpaceCloudRuntime.Outcome.CONTINUE,view);
        if(!writes){
            clearReadStage(app,binding);
            return new SpaceCloudRuntime.Result(SpaceCloudRuntime.Outcome.DONE,view);
        }
        long remaining=budgetNanos-(System.nanoTime()-started);
        if(remaining<=HTTPS_MARGIN)
            return new SpaceCloudRuntime.Result(SpaceCloudRuntime.Outcome.CONTINUE,view);
        SpaceCloudRuntime.Result writer=writeCatalog(app,profile,binding,proof,cancel,remaining);
        if(writer.outcome==SpaceCloudRuntime.Outcome.DONE)clearReadStage(app,binding);
        SpaceCloudRuntime.Plan stats=writer.plan==null?view:new SpaceCloudRuntime.Plan(
            writer.plan.localFiles,writer.plan.localBytes,view.remoteBytes,view.verified,false,false);
        return new SpaceCloudRuntime.Result(writer.outcome,stats);
    }
    private static void reauthorize(Context app,SpaceCloudRuntime.Profile p,SpaceCloudOwnership.Trust binding,
                                    SpaceCloudRuntime.Cancel cancel)throws IOException{
        SpaceCloudConfig.State expected=SpaceCloudConfig.state(app);
        BooleanSupplier live=()->cancel.getAsBoolean()&&p.generation.equals(expected.generation)&&
            SpaceCloudConfig.canBatch(app,expected)&&SpaceCloudOwnership.current(app,binding)&&
            SpaceCloudJobs.allowed(app,cancel.network,p.unmetered);
        try(CloudTransport s3=transport(p,cancel.network,live)){
            Runnable unwatch=cancel.watch(s3::close);
            try{
                for(CloudRoster.Member m:binding.grant.roster.members.values())if(m.reservedBytes>0){
                    s3.requireAccess(m.signingKey);
                    return;
                }
                throw trust();
            }finally{unwatch.run();}
        }catch(IOException denied){if(CloudTransport.invalidAccess(denied))throw access();throw denied;}
    }
    static void requireWriterOriginal(BooleanSupplier lifecycle,BooleanSupplier current,BooleanSupplier withinWindow)
            throws IOException {
        if(Thread.currentThread().isInterrupted()||!lifecycle.getAsBoolean())
            throw new InterruptedIOException("Cloud write paused");
        if(!current.getAsBoolean())throw new IOException("Original access changed");
        // Opening a source follows bounded disk work. The soft deadline can
        // cross in that gap even when the file and its authorization are valid.
        if(!withinWindow.getAsBoolean())throw new InterruptedIOException("Cloud write window ended");
    }
    static boolean softWriterYield(IOException failure,BooleanSupplier lifecycle,BooleanSupplier withinWindow){
        return failure instanceof InterruptedIOException&&!Thread.currentThread().isInterrupted()&&
            lifecycle.getAsBoolean()&&!withinWindow.getAsBoolean();
    }
    static PackedFiles.Source writerOriginal(Context app,SpaceHub hub,SpaceFile original,
                                            BooleanSupplier lifecycle,BooleanSupplier withinWindow)throws IOException{
        BooleanSupplier current=()->original!=null&&hub.current(original);
        requireWriterOriginal(lifecycle,current,withinWindow);
        return new PackedFiles.Source(){
            public InputStream open()throws IOException{
                requireWriterOriginal(lifecycle,current,withinWindow);
                return original.stream(app);
            }
            public byte[] read(long offset,int count)throws IOException{
                try{return SpaceFiles.readCloudBlock(app,original,offset,count,
                    ()->lifecycle.getAsBoolean()&&withinWindow.getAsBoolean()&&current.getAsBoolean());}
                catch(InterruptedIOException stopped){
                    // A changed file remains a failure even at the end of a slice.
                    requireWriterOriginal(lifecycle,current,withinWindow);
                    throw stopped;
                }
            }
        };
    }
    private static SpaceCloudRuntime.Result writeCatalog(Context app,SpaceCloudRuntime.Profile p,
                   SpaceCloudOwnership.Trust binding,CloudAdmission.Proof provider,
                   SpaceCloudRuntime.Cancel cancel,long budgetNanos)throws IOException {
        long start=System.nanoTime();
        synchronized(INDEX_LEASE){
            SpaceHub hub=SpaceHub.get(app);
            int group=hub.session();
            SpaceCloudConfig.State profile=SpaceCloudConfig.state(app);
            CloudRoster.Verified trust=binding.grant.roster;
            CloudRoster.Member allocation=trust.members.get(hub.self());
            if(allocation==null||allocation.reservedBytes<=0||!p.generation.equals(profile.generation))throw trust();
            BooleanSupplier approved=()->SpaceCloudConfig.writerApproved(SpaceCloudConfig.state(app),p.generation,
                p.maxBytes,allocation.reservedBytes,provider,System.currentTimeMillis());
            if(!approved.getAsBoolean())throw trust();
            // Select one writer while holding the existing lease. Any armed
            // profile that loses proof, consent or its marker stops, never V1.
            SpacePackageEvidence.Admission packages=SpacePackageEvidence.armed(app,p)
                ?SpacePackageEvidence.read(app,p,binding,provider):null;
            if(packages!=null&&(!hub.self().equals(packages.member)||!SpacePackageEvidence.writerCurrent(app,p,packages)))
                throw new SpaceCloudRuntime.Blocked(SpaceCloudRuntime.Blocked.Reason.PACKAGES);
            long cap=p.maxBytes; // exact local consent, already <= the signed member allocation
            BooleanSupplier admitted=()->hub.session()==group&&hub.enabled()&&cancel.getAsBoolean()&&
                 SpaceCloudOwnership.current(app,binding)&&approved.getAsBoolean()&&
                 (packages==null?!SpacePackageEvidence.armed(app,p):SpacePackageEvidence.writerCurrent(app,p,packages))&&
                 SpaceCloudJobs.allowed(app,cancel.network,p.unmetered);
            // Yield new requests before Android's hard stop. Reserve enough
            // margin for the single bounded in-flight HTTPS call to finish.
            long soft=Math.max(1L,budgetNanos-HTTPS_MARGIN);
            cancel.phase(SpaceCloudRuntime.WaitReason.ORIGINALS);
            SpaceHub.Census authorization;
            try{authorization=hub.writerCensus(admitted,soft-(System.nanoTime()-start));}
            catch(InterruptedIOException stopped){throw stopped;}
            catch(IOException incomplete){return new SpaceCloudRuntime.Result(SpaceCloudRuntime.Outcome.WAIT,null);}
            if(authorization==null||System.nanoTime()-start>=soft)
                return new SpaceCloudRuntime.Result(SpaceCloudRuntime.Outcome.CONTINUE,null);
            cancel.phase(SpaceCloudRuntime.WaitReason.COPY);
            List<SpaceFile> originals=authorization.files;
            BooleanSupplier lifecycle=()->admitted.getAsBoolean()&&hub.cloudCensusCurrent(authorization);
            BooleanSupplier withinWindow=()->System.nanoTime()-start<soft;
            BooleanSupplier live=()->lifecycle.getAsBoolean()&&withinWindow.getAsBoolean();
            long bytes=0;
            List<CloudBatch.FileEntry> census=new ArrayList<>(originals.size());
            Map<String,SpaceFile> indexed=new HashMap<>();
            for(SpaceFile f:originals){
                bytes=Math.addExact(bytes,f.size);indexed.put(f.id,f);
                census.add(new CloudBatch.FileEntry(f.id,f.name,f.mime,f.path,f.size,f.date));
            }
            File root=SpaceCloudOwnership.folder(app,trust.vault);
            File workspace=new File(root,"writer-"+hub.self());
            if(!workspace.isDirectory()&&!workspace.mkdirs())throw new IOException("Unable to create private cloud work queue");
            if(workspace.getUsableSpace()<64L*1024*1024)return new SpaceCloudRuntime.Result(SpaceCloudRuntime.Outcome.LOW_SPACE,null);
            if(packages==null&&!Files.notExists(workspace.toPath().resolve("package-v3")))throw trust();
            File ledgerPath=new File(workspace,"budget-v1.log");
            try(CloudLedger ledger=new CloudLedger(ledgerPath,cap,SpaceCloudOwnership.ledgerInitPermitted(trust.vault,hub.self()));
                CloudTransport bucket=transport(p,cancel.network,live,packages==null?ledger:null,()->packages==null&&live.getAsBoolean())){
                SpaceCloudOwnership.rememberLedger(trust.vault,hub.self());
                Runnable unwatch=cancel.watch(bucket::close);
                try{
                    CloudMilestones high=openMilestones(app,root,trust);
                    high.acceptWitnesses(trust,binding.grant.witnesses);
                    PackedFiles packs=new PackedFiles(p.vaultId,p.recovery,bucket);
                    CloudIndex index=new CloudIndex(p.vaultId,p.recovery,bucket);
                    CloudWriter.Source originalsById=id->writerOriginal(app,hub,indexed.get(id),lifecycle,withinWindow);
                    if(packages!=null){
                        Network route=cancel.network;
                        CloudPackages.Permit access=packages.authors.get(packages.member).permit;
                        CloudMixedHead.Checkpoint floor=SpacePackageEvidence.floor(app,p,packages,packages.member);
                        try(CloudPackageTransport writer=CloudPackageTransport.connect(access,p.accessKey,p.secret,
                                route.getSocketFactory(),name->Arrays.asList(route.getAllByName(name)),ledger,live,live)){
                            Runnable stop=cancel.watch(writer::close);
                            try{
                                CloudPackageWriter.Result result=CloudPackageWriter.step(workspace.toPath(),access,binding.grant,
                                    binding.device,p.recovery,writer,ledger,index,packs,high,floor,census,originalsById,SpaceAuto.cloudRevisions(app,indexed),
                                    ()->hub.cloudCensusCurrent(authorization),live);
                                SpacePackageEvidence.acknowledge(app,p,packages,
                                    Collections.singletonMap(packages.member,result.acknowledged),live);
                                CloudPackageWriter.finish(workspace.toPath(),binding.grant,p.recovery,result.acknowledged);
                                if(result.acknowledged.sequence>floor.sequence)recentView=null;
                                if(!live.getAsBoolean())throw new InterruptedIOException("Cloud work paused");
                                cancel.report(new SpaceCloudRuntime.Progress(result.checked,census.size(),ledger.accounted()));
                                return new SpaceCloudRuntime.Result(result.complete?SpaceCloudRuntime.Outcome.DONE:
                                    SpaceCloudRuntime.Outcome.CONTINUE,
                                    new SpaceCloudRuntime.Plan(census.size(),bytes,-1,result.verified,false,false));
                            }catch(SpaceAuto.UnversionedSource unsupported){
                                cancel.phase(SpaceCloudRuntime.WaitReason.SOURCE_REVISION);
                                return new SpaceCloudRuntime.Result(SpaceCloudRuntime.Outcome.WAIT,null);
                            }catch(CloudPackageWriter.PendingPublication uncertain){
                                cancel.phase(SpaceCloudRuntime.WaitReason.PACKAGE_CONFIRMATION);
                                return new SpaceCloudRuntime.Result(SpaceCloudRuntime.Outcome.WAIT,null);
                            }finally{stop.run();}
                        }
                    }
                    CloudWriter worker=new CloudWriter(workspace.toPath(),hub.self(),binding.device,trust,p.recovery,packs,index,high);
                    CloudWriter.Result update=worker.step(census,originalsById,64,WRITER_PACKS_PER_PHASE,
                        ()->hub.cloudCensusCurrent(authorization),live);
                    cancel.report(new SpaceCloudRuntime.Progress(update.checked,update.total,ledger.accounted()));
                    SpaceCloudRuntime.Outcome status=update.complete?SpaceCloudRuntime.Outcome.DONE:SpaceCloudRuntime.Outcome.CONTINUE;
                    int verified=update.verified==null?0:update.verified.rows.size();
                    return new SpaceCloudRuntime.Result(status,
                        new SpaceCloudRuntime.Plan(census.size(),bytes,-1,verified,false,false));
                }finally{unwatch.run();}
            }catch(CloudLedger.Limit exhausted){return new SpaceCloudRuntime.Result(SpaceCloudRuntime.Outcome.OVER_LIMIT,null);}
            catch(IOException fail){
                if(CloudTransport.invalidAccess(fail))throw access();
                if(softWriterYield(fail,lifecycle,withinWindow))
                    return new SpaceCloudRuntime.Result(SpaceCloudRuntime.Outcome.CONTINUE,null);
                throw fail;
            }
        }
    }
    private static CloudMilestones openMilestones(Context app,File folder,CloudRoster.Verified trust)throws IOException{
        File snapshot=new File(folder,"heads-v1.bin");
        SharedPreferences marks=app.getSharedPreferences("notes-cloud-index-checkpoints-v1",Context.MODE_PRIVATE);
        CloudMilestones high=CloudMilestones.admitted(snapshot.toPath(),trust,!marks.getBoolean(trust.vault,false));
        if(!marks.getBoolean(trust.vault,false)&&!marks.edit().putBoolean(trust.vault,true).commit())
            throw new IOException("Cannot protect archive checkpoints");
        return high;
    }
    static SpaceCloudRuntime.Plan estimateLocal(SpaceHub hub,boolean original){
        if(!original)return new SpaceCloudRuntime.Plan(0,0,-1,0,false,false);
        try{
            List<SpaceFile> local=hub.cloudOriginals();long bytes=0;
            for(SpaceFile f:local)bytes=Math.addExact(bytes,f.size);
            return new SpaceCloudRuntime.Plan(local.size(),bytes,-1,0,false,false);
        }catch(IOException|ArithmeticException invalid){return new SpaceCloudRuntime.Plan(0,-1,-1,0,false,false);}
    }
    private static SpaceCloudRuntime.Plan readCatalog(Context app,SpaceCloudRuntime.Profile p,SpaceCloudRuntime.Cancel cancel,
                        SpaceCloudOwnership.Trust binding,CloudAdmission.Proof provider,boolean publish,
                        BooleanSupplier time,long[] signedBytes)throws IOException {
        synchronized(INDEX_LEASE){
            SpaceHub hub=SpaceHub.get(app);
            final int group=hub.session();
            SpaceCloudConfig.State profileState=SpaceCloudConfig.state(app);
            BooleanSupplier admitted=()->hub.session()==group&&hub.enabled()&&cancel.getAsBoolean()&&
                SpaceCloudOwnership.current(app,binding)&&System.currentTimeMillis()<provider.generationExpires&&
                SpaceCloudJobs.allowed(app,cancel.network,p.unmetered)&&
                (publish?SpaceCloudConfig.canBatch(app,profileState):SpaceCloudConfig.same(app,profileState));
            BooleanSupplier live=()->admitted.getAsBoolean()&&time.getAsBoolean();
            if(!admitted.getAsBoolean()||!profileState.generation.equals(p.generation))throw new InterruptedIOException();
            if(!time.getAsBoolean())return null;
            CloudRoster.Verified trust=binding.grant.roster;
            File folder=SpaceCloudOwnership.folder(app,trust.vault);
            try(CloudTransport s3=transport(p,cancel.network,live)){
                Runnable unwatch=cancel.watch(s3::close);
                try{
                    CloudMilestones high=openMilestones(app,folder,trust);
                    high.acceptWitnesses(trust,binding.grant.witnesses);
                    CloudIndex index=new CloudIndex(p.vaultId,p.recovery,s3);
                    CloudArchiveProjection projection=publish?
                        CloudArchiveProjection.readStaged(index,trust,high,readStage(app,binding),p.recovery,live):
                        CloudArchiveProjection.read(index,trust,high,live);
                    if(signedBytes!=null)for(CloudArchiveProjection.Entry e:projection.items){
                        if(e.author.equals(hub.self()))signedBytes[0]=Math.addExact(signedBytes[0],e.row.size);
                    }
                    long logical=projection.logicalBytes;
                    int count=projection.items.size();
                    boolean packageMore=false;
                    if(publish){
                        List<SpaceFile> rows=new ArrayList<>(projection.items.size());
                        Set<String> legacyIDs=new HashSet<>();
                        for(CloudArchiveProjection.Entry e:projection.items){
                            CloudIndex.Row row=e.row;
                            rows.add(SpaceFile.cloud(row.id,e.author,row.name,row.mime,row.path,row.size,row.date,
                                false,new Bound(app,hub,group,profileState,binding,provider.generationExpires,e.author,row)));
                            legacyIDs.add(e.author+"/"+row.id);
                        }
                        String viewScope=p.generation+"/"+binding.generation+"/"+provider.identity;
                        BooleanSupplier projectionLive=live;
                        if(SpacePackageEvidence.armed(app,p)){
                            // Known V1 entries remain separate. From here on invalid
                            // package evidence/rows deny this refresh, not a V1-only
                            // replacement of the prior mixed collection.
                            SpacePackageEvidence.Admission pkg=SpacePackageEvidence.read(app,p,binding,provider);
                            BooleanSupplier packagesLive=()->live.getAsBoolean()&&SpacePackageEvidence.current(app,p,pkg);
                            Map<String,CloudMixedHead.Checkpoint> ready=new TreeMap<>();
                            for(Map.Entry<String,SpacePackageEvidence.Entry> author:pkg.authors.entrySet()){
                                try(PackageProjection route=openPackageProjection(p,cancel,author.getValue().permit,packagesLive)){
                                    CloudMixedProjection opened=CloudMixedProjection.latest(route.permit,binding.grant,
                                        SpacePackageEvidence.floor(app,p,pkg,author.getKey()),route.transport,p.recovery,
                                        (device,exact)->{
                                            CloudIndex.Checkpoint known=high.get(device);
                                            if(!exact.equals(known==null?"":known.object))throw trust();
                                            if(known!=null)index.verifyOldWitness(device,trust.members.get(device).signingKey,exact,packagesLive);
                                        },packagesLive);
                                    for(CloudMixedProjection.Row entry:opened.rows){
                                        if(rows.size()>=50_000||!legacyIDs.add(entry.author+"/"+entry.id))throw trust();
                                        rows.add(SpaceFile.cloud(entry.id,entry.author,entry.name,entry.mime,entry.path,entry.size,entry.date,false,
                                            new BoundPackage(app,hub,group,profileState,binding,pkg,route.permit,opened.head,entry)));
                                        logical=Math.addExact(logical,entry.size);
                                    }
                                    ready.put(author.getKey(),opened.head);
                                    packageMore|=opened.more;
                                }
                            }
                            // Do not advance a floor on only an accepted COMMIT:
                            // all metadata for the complete collection is now verified.
                            SpacePackageEvidence.acknowledge(app,p,pkg,ready,packagesLive);
                            viewScope+="/packages/"+pkg.revision;
                            projectionLive=packagesLive;
                        }
                        if(!hub.publishCloud(group,viewScope,rows,projection.labels,projectionLive))throw new InterruptedIOException();
                        count=rows.size();
                    }
                    // Logical originals; provider-independent and never a bill.
                    return new SpaceCloudRuntime.Plan(-1,-1,logical,count,null,packageMore);
                }finally{unwatch.run();}
            }catch(IOException fail){
                if(CloudTransport.invalidAccess(fail))throw access();
                if(fail instanceof InterruptedIOException&&!time.getAsBoolean()&&admitted.getAsBoolean())return null;
                throw fail;
            }
        }
    }
    private static Path readStage(Context app,SpaceCloudOwnership.Trust binding){
        return SpaceCloudOwnership.folder(app,binding.grant.roster.vault).toPath().resolve("read-stage-v1");
    }
    private static void clearReadStage(Context app,SpaceCloudOwnership.Trust binding){
        synchronized(INDEX_LEASE){
            Path stage=readStage(app,binding);
            // Do not touch the previous high-water mark, queue or any originals.
            // Treat cleanup after success as best effort, not a failed sync.
            if(!Files.isDirectory(stage,LinkOption.NOFOLLOW_LINKS))return;
            try(DirectoryStream<Path> authors=Files.newDirectoryStream(stage)){
                for(Path author:authors)if(Files.isDirectory(author,LinkOption.NOFOLLOW_LINKS)){
                    try(DirectoryStream<Path> pages=Files.newDirectoryStream(author)){
                        for(Path page:pages)if(Files.isRegularFile(page,LinkOption.NOFOLLOW_LINKS))Files.deleteIfExists(page);
                    }
                    Files.deleteIfExists(author);
                }
                Files.deleteIfExists(stage);
            }catch(IOException ignored){}
        }
    }

    private static final class BoundPackage implements SpaceCloudCatalog.Read {
        final Context app;
        final SpaceHub hub;
        final int group;
        final SpaceCloudConfig.State profile;
        final SpaceCloudOwnership.Trust binding;
        final SpacePackageEvidence.Admission evidence;
        final CloudPackages.Permit permit;
        final CloudMixedHead.Checkpoint head;
        final CloudMixedProjection.Row entry;
        BoundPackage(Context app,SpaceHub hub,int group,SpaceCloudConfig.State profile,SpaceCloudOwnership.Trust binding,
                     SpacePackageEvidence.Admission evidence,CloudPackages.Permit permit,CloudMixedHead.Checkpoint head,
                     CloudMixedProjection.Row entry){
            this.app=app;this.hub=hub;this.group=group;this.profile=profile;this.binding=binding;
            this.evidence=evidence;this.permit=permit;this.head=head;this.entry=entry;
        }
        @Override public String token(){return profile.generation+"/"+binding.generation+"/packages/"+evidence.revision+"/"+head.digest+"/"+entry.id;}
        @Override public boolean current(){
            return hub.session()==group&&hub.enabled()&&SpaceCloudConfig.active(app,profile)&&SpaceCloudOwnership.current(app,binding)&&
                SpacePackageEvidence.current(app,binding.grant.roster.vault,evidence)&&
                permit.currentAt(System.currentTimeMillis())&&hub.cloud.hasVersion(entry.author,entry.id,token());
        }
        @Override public boolean online(){return current()&&SpaceCloudJobs.activeNetwork(app,false)!=null;}
        @Override public byte[] expectedHash()throws IOException{
            if(!current())throw new InterruptedIOException();
            byte[] exact=entry.expectedHash();
            if(exact==null){try(PackageFile file=openFile()){return file.expectedHash();}}
            if(!current())throw new InterruptedIOException();return exact;
        }
        @Override public byte[] read(long offset,int count)throws IOException{
            try(SpaceCloudCatalog.Session file=open()){return file.read(offset,count);}
        }
        @Override public SpaceCloudCatalog.Session open()throws IOException{return openFile();}
        private PackageFile openFile()throws IOException{
            Network route=SpaceCloudJobs.activeNetwork(app,false);
            if(!current()||route==null)throw new IOException("Archive unavailable");
            BooleanSupplier live=()->current()&&SpaceCloudJobs.allowed(app,route,false)&&!Thread.currentThread().isInterrupted();
            // The profile bytes outlive this call because a segmented
            // session creates a new owned cancellable client for each frame.
            SpaceCloudRuntime.Profile credential=SpaceCloudConfig.open(app,profile,true);
            CloudPackageTransport metadata=null;
            try{
                metadata=openClient(credential,route,live);
                CloudPackageTransport owned=metadata;
                CloudMixedProjection.Session selected=CloudMixedProjection.open(permit,binding.grant,head,entry,owned,
                    valid->openClient(credential,route,()->live.getAsBoolean()&&valid.getAsBoolean()),credential.recovery,live);
                return new PackageFile(selected,owned,credential);
            }catch(IOException|RuntimeException denied){if(metadata!=null)metadata.close();credential.close();throw denied;}
        }
        private CloudPackageTransport openClient(SpaceCloudRuntime.Profile p,Network n,BooleanSupplier live)throws IOException{
            return CloudPackageTransport.connect(permit,p.accessKey,p.secret,n.getSocketFactory(),
                name->Arrays.asList(n.getAllByName(name)),null,live,()->false);
        }
    }

    private static final class PackageFile implements SpaceCloudCatalog.Session {
        private final CloudMixedProjection.Session reader;
        private final CloudPackageTransport connection;
        private final SpaceCloudRuntime.Profile credential;
        PackageFile(CloudMixedProjection.Session reader,CloudPackageTransport connection,SpaceCloudRuntime.Profile credential){
            this.reader=reader;this.connection=connection;this.credential=credential;
        }
        public byte[] read(long offset,int count)throws IOException{return reader.read(offset,count);}
        byte[] expectedHash()throws IOException{return reader.expectedHash();}
        public void close(){try{reader.close();}finally{try{connection.close();}finally{credential.close();}}}
    }

    private static final class Bound implements SpaceCloudCatalog.Read {
        final Context app;
        final SpaceHub hub;
        final int group;
        final SpaceCloudConfig.State profile;
        final SpaceCloudOwnership.Trust binding;
        final CloudIndex.Row row;
        final String author;
        final long providerExpiry;
        Bound(Context app,SpaceHub hub,int group,SpaceCloudConfig.State profile,SpaceCloudOwnership.Trust binding,
              long providerExpiry,String author,CloudIndex.Row row){
            this.app=app;this.hub=hub;this.group=group;this.profile=profile;this.binding=binding;
            this.providerExpiry=providerExpiry;this.author=author;this.row=row;
        }
        public String token(){return profile.generation+"/"+binding.generation+"/"+row.descriptor;}
        public boolean current(){
            return hub.session()==group&&hub.enabled()&&SpaceCloudConfig.active(app,profile)&&SpaceCloudOwnership.current(app,binding)
                &&System.currentTimeMillis()<providerExpiry&&hub.cloud.hasVersion(author,row.id,token());
        }
        public boolean online(){return current()&&SpaceCloudJobs.activeNetwork(app,false)!=null;}
        public byte[] expectedHash()throws IOException{try(FileReader file=connect()){return file.route.expectedHash();}}
        public byte[] read(long offset,int count)throws IOException{try(FileReader file=connect()){return file.read(offset,count);}}
        public SpaceCloudCatalog.Session open()throws IOException{return connect();}
        private FileReader connect()throws IOException{
            Network n=SpaceCloudJobs.activeNetwork(app,false);
            if(!current()||n==null)throw new IOException("Archive unavailable");
            BooleanSupplier live=()->!Thread.currentThread().isInterrupted()&&current()&&SpaceCloudJobs.allowed(app,n,false);
            try(SpaceCloudRuntime.Profile p=SpaceCloudConfig.open(app,profile,true)){
                CloudTransport transport=transport(p,n,live);
                try{
                    CloudIndex index=new CloudIndex(p.vaultId,p.recovery,transport);
                    PackedFiles packs=new PackedFiles(p.vaultId,p.recovery,transport);
                    CloudRoute route=CloudRoute.open(packs,index,row,(off,count)->hub.cloudCandidate(author,row.id,off,count),live);
                    return new FileReader(route,transport);
                }catch(IOException|RuntimeException denied){transport.close();throw denied;}
            }
        }
    }
    private static final class FileReader implements SpaceCloudCatalog.Session {
        final CloudRoute route;final CloudTransport connection;
        FileReader(CloudRoute route,CloudTransport connection){this.route=route;this.connection=connection;}
        public byte[] read(long offset,int count)throws IOException{return route.read(offset,count);}
        public void close(){route.close();connection.close();}
    }
}
