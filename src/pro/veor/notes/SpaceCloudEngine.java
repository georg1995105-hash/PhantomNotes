package pro.veor.notes;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.Network;
import java.io.*;
import java.util.*;
import java.util.function.BooleanSupplier;
import pro.veor.notes.cloudlab.*;

/** Real Android reader + job boundary. A profile saved on a device doesn't
 * enable writes. Provider validation and isolated protected writer are a
 * release gate, not a setting a user/malformed invite can bypass. */
final class SpaceCloudEngine implements SpaceCloudRuntime.Backend {
    private static final SpaceCloudEngine ENGINE=new SpaceCloudEngine();
    private static final Object INDEX_LEASE=new Object();
    // Remains false until isolated real API tests, separately scoped grants
    // and destructive overwrite/admin recovery acceptance have passed.
    private static final boolean PROVIDER_ACCEPTED=false;
    static void bootstrap(){SpaceCloudRuntime.install(ENGINE);}
    static boolean providerAccepted(){return PROVIDER_ACCEPTED;}
    private static SpaceCloudRuntime.Blocked trust(){return new SpaceCloudRuntime.Blocked(SpaceCloudRuntime.Blocked.Reason.TRUST);}
    private static SpaceCloudRuntime.Blocked access(){return new SpaceCloudRuntime.Blocked(SpaceCloudRuntime.Blocked.Reason.ACCESS);}
    private static CloudTransport transport(SpaceCloudRuntime.Profile p,Network n,BooleanSupplier active)throws IOException {
        return transport(p,n,active,null,()->false);
    }
    private static CloudTransport transport(SpaceCloudRuntime.Profile p,Network n,BooleanSupplier active,
                                            CloudLedger quota,BooleanSupplier mayWrite)throws IOException {
        if(n==null)throw new IOException("No assigned network");
        return new CloudTransport(p.bucket,p.vaultId,p.accessKey,p.secret,quota,active,mayWrite,
            n.getSocketFactory(),name->Arrays.asList(n.getAllByName(name)));
    }
    private static void valid(SpaceCloudRuntime.Cancel c,SpaceCloudRuntime.Profile p,SpaceCloudOwnership.Trust trust)throws IOException{
        c.throwIfCancelled();
        if(!PROVIDER_ACCEPTED||System.currentTimeMillis()>=trust.grant.expiresAt||
           System.currentTimeMillis()>=p.expiresAt)throw trust();
    }
    @Override public SpaceCloudRuntime.Plan inspect(Context app,SpaceCloudRuntime.Profile profile,
                                                    SpaceCloudRuntime.Cancel cancel)throws IOException{
        SpaceCloudOwnership.Trust binding=SpaceCloudOwnership.read(app,profile);
        valid(cancel,profile,binding);
        SpaceHub hub=SpaceHub.get(app);
        SpaceCloudRuntime.Plan local=estimateLocal(hub,profile.writer);
        return readCatalog(app,profile,cancel,binding,local,false);
    }
    @Override public SpaceCloudRuntime.Result sync(Context app,SpaceCloudRuntime.Profile profile,SpaceCloudRuntime.Cancel cancel,
                                                  boolean mayUpload,long budgetNanos)throws IOException{
        SpaceCloudOwnership.Trust binding=SpaceCloudOwnership.read(app,profile);
        valid(cancel,profile,binding);
        if(profile.writer){
            if(!mayUpload||profile.maxBytes<=0)throw trust();
            return writeCatalog(app,profile,binding,cancel,budgetNanos);
        }
        return new SpaceCloudRuntime.Result(SpaceCloudRuntime.Outcome.DONE,
            readCatalog(app,profile,cancel,binding,estimateLocal(SpaceHub.get(app),false),true));
    }
    private static SpaceCloudRuntime.Result writeCatalog(Context app,SpaceCloudRuntime.Profile p,
                   SpaceCloudOwnership.Trust binding,SpaceCloudRuntime.Cancel cancel,long budgetNanos)throws IOException {
        synchronized(INDEX_LEASE){
            SpaceHub hub=SpaceHub.get(app);
            SpaceHub.Census authorization;
            try{authorization=hub.cloudCensus();}
            catch(IOException incomplete){return new SpaceCloudRuntime.Result(SpaceCloudRuntime.Outcome.WAIT,null);}
            List<SpaceFile> originals=authorization.files;
            int group=hub.session();
            SpaceCloudConfig.State profile=SpaceCloudConfig.state(app);
            CloudRoster.Verified trust=binding.grant.roster;
            CloudRoster.Member allocation=trust.members.get(hub.self());
            if(allocation==null||allocation.reservedBytes<=0||!p.generation.equals(profile.generation))throw trust();
            long cap=Math.min(p.maxBytes,allocation.reservedBytes), start=System.nanoTime();
            BooleanSupplier lifecycle=()->hub.session()==group&&hub.enabled()&&cancel.getAsBoolean()&&
                 SpaceCloudConfig.canBatch(app,profile)&&SpaceCloudOwnership.current(app,binding)&&
                 SpaceCloudJobs.allowed(app,cancel.network,p.unmetered)&&hub.cloudCensusCurrent(authorization);
            // Yield new requests before Android's hard stop. Reserve enough
            // margin for the single bounded in-flight HTTPS call to finish.
            long soft=Math.max(1L,budgetNanos-java.util.concurrent.TimeUnit.SECONDS.toNanos(50));
            BooleanSupplier live=()->lifecycle.getAsBoolean()&&System.nanoTime()-start<soft;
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
            File ledgerPath=new File(workspace,"budget-v1.log");
            try(CloudLedger ledger=new CloudLedger(ledgerPath,cap,SpaceCloudOwnership.ledgerInitPermitted(trust.vault,hub.self()));
                CloudTransport bucket=transport(p,cancel.network,live,ledger,live)){
                SpaceCloudOwnership.rememberLedger(trust.vault,hub.self());
                Runnable unwatch=cancel.watch(bucket::close);
                try{
                    CloudMilestones high=openMilestones(app,root,trust);
                    high.acceptWitnesses(trust,binding.grant.witnesses);
                    PackedFiles packs=new PackedFiles(p.vaultId,p.recovery,bucket);
                    CloudIndex index=new CloudIndex(p.vaultId,p.recovery,bucket);
                    CloudWriter worker=new CloudWriter(workspace.toPath(),hub.self(),binding.device,trust,p.recovery,packs,index,high);
                    CloudWriter.Result update=worker.step(census,id->{
                        SpaceFile f=indexed.get(id);
                        if(f==null||!live.getAsBoolean()||!hub.current(f))throw new IOException("Original access changed");
                        return new PackedFiles.Source(){
                            public InputStream open()throws IOException{return f.stream(app);}
                            public byte[] read(long offset,int count)throws IOException{
                                if(!live.getAsBoolean()||!hub.current(f))throw new InterruptedIOException();
                                return SpaceFiles.read(app,f,offset,count);
                            }
                        };
                    },64,2,()->hub.cloudCensusCurrent(authorization),live);
                    cancel.report(new SpaceCloudRuntime.Progress(update.checked,update.total,ledger.accounted()));
                    SpaceCloudRuntime.Outcome status=update.complete?SpaceCloudRuntime.Outcome.DONE:SpaceCloudRuntime.Outcome.CONTINUE;
                    int verified=update.verified==null?0:update.verified.rows.size();
                    return new SpaceCloudRuntime.Result(status,
                        new SpaceCloudRuntime.Plan(census.size(),bytes,ledger.accounted(),verified,true,false));
                }finally{unwatch.run();}
            }catch(CloudLedger.Limit exhausted){return new SpaceCloudRuntime.Result(SpaceCloudRuntime.Outcome.OVER_LIMIT,null);}
            catch(InterruptedIOException interrupted){
                if(lifecycle.getAsBoolean()&&System.nanoTime()-start>=soft)
                    return new SpaceCloudRuntime.Result(SpaceCloudRuntime.Outcome.CONTINUE,null);
                throw interrupted;
            }
            catch(IOException fail){if(CloudTransport.invalidAccess(fail))throw access();throw fail;}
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
                        SpaceCloudOwnership.Trust binding,SpaceCloudRuntime.Plan local,boolean publish)throws IOException {
        synchronized(INDEX_LEASE){
            SpaceHub hub=SpaceHub.get(app);
            final int group=hub.session();
            SpaceCloudConfig.State profileState=SpaceCloudConfig.state(app);
            BooleanSupplier live=()->hub.session()==group&&hub.enabled()&&cancel.getAsBoolean()&&
                SpaceCloudOwnership.current(app,binding)&&SpaceCloudJobs.allowed(app,cancel.network,p.unmetered)&&
                (publish?SpaceCloudConfig.active(app,profileState):SpaceCloudConfig.same(app,profileState));
            if(!live.getAsBoolean()||!profileState.generation.equals(p.generation))throw new InterruptedIOException();
            CloudRoster.Verified trust=binding.grant.roster;
            File folder=SpaceCloudOwnership.folder(app,trust.vault);
            try(CloudTransport s3=transport(p,cancel.network,live)){
                Runnable unwatch=cancel.watch(s3::close);
                try{
                    CloudMilestones high=openMilestones(app,folder,trust);
                    high.acceptWitnesses(trust,binding.grant.witnesses);
                    CloudIndex index=new CloudIndex(p.vaultId,p.recovery,s3);
                    long bytes=0;int files=0;Map<String,String> names=new LinkedHashMap<>();
                    List<SpaceFile> rows=new ArrayList<>();
                    for(CloudRoster.Member author:trust.members.values()){
                        valid(cancel,p,binding);
                        if(author.reservedBytes<=0)continue;
                        names.put(author.device,author.name);
                        CloudIndex.Head trusted=index.latest(author.device,author.signingKey,high.get(author.device),live);
                        if(trusted==null)continue;
                        high.acceptHead(trust,trusted);
                        for(CloudIndex.Row row:trusted.rows){
                            if(++files>50_000)throw new IOException("Cloud catalog limit exceeded");
                            bytes=Math.addExact(bytes,row.size);
                            if(publish)rows.add(SpaceFile.cloud(row.id,author.device,row.name,row.mime,row.path,row.size,row.date,
                                false,new Bound(app,hub,group,profileState,binding,author.device,row)));
                        }
                    }
                    if(publish&&!hub.publishCloud(group,p.generation+"/"+binding.generation,rows,names,live))throw new InterruptedIOException();
                    // bytes describes confirmed logical corpus only, not billing
                    // (versions, overwritten losses and orphan packs excluded).
                    return new SpaceCloudRuntime.Plan(local.localFiles,local.localBytes,bytes,files,false,false);
                }finally{unwatch.run();}
            }catch(IOException fail){if(CloudTransport.invalidAccess(fail))throw access();throw fail;}
        }
    }
    private static final class Bound implements SpaceCloudCatalog.Read {
        final Context app;
        final SpaceHub hub;
        final int group;
        final SpaceCloudConfig.State profile;
        final SpaceCloudOwnership.Trust binding;
        final CloudIndex.Row row;
        final String author;
        Bound(Context app,SpaceHub hub,int group,SpaceCloudConfig.State profile,SpaceCloudOwnership.Trust binding,String author,CloudIndex.Row row){
            this.app=app;this.hub=hub;this.group=group;this.profile=profile;this.binding=binding;this.author=author;this.row=row;
        }
        public String token(){return profile.generation+"/"+binding.generation+"/"+row.descriptor;}
        public boolean current(){
            return hub.session()==group&&hub.enabled()&&SpaceCloudConfig.active(app,profile)&&SpaceCloudOwnership.current(app,binding)
                &&hub.cloud.hasVersion(author,row.id,token());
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
