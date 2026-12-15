package pro.veor.notes.cloudlab;

import java.io.*;
import java.nio.file.*;
import java.util.*;
import static pro.veor.notes.cloudlab.PackedFiles.*;

/** Browser/viewer originals are not saved. This is only private signed metadata
 * high-water required to reject rollback across process restarts. On losing it,
 * enroll from a trusted owner checkpoint; never fall back to an old bucket LIST. */
public final class CloudMilestones {
    private static final int MAGIC=0x424b4d31;
    private static final int MAX_BYTES=16384;
    private final String scope;
    private final Path file;
    private long epoch;
    private String roster;
    private Map<String,CloudIndex.Checkpoint> heads;
    public CloudMilestones(Path file,String vault,long trustedEpoch,String trustedRoster,boolean initialize)throws IOException{
        this(file,vault,trustedEpoch,trustedRoster,initialize,false);
    }
    public static CloudMilestones admitted(Path file,CloudRoster.Verified fresh,boolean initialize)throws IOException{
        CloudMilestones state=new CloudMilestones(file,fresh.vault,fresh.epoch,fresh.fingerprint,initialize,true);
        // Only a signed CloudRoster.Verified may authorize an epoch transition.
        state.acceptRoster(fresh);return state;
    }
    public static Map<String,CloudIndex.Checkpoint> witnessesFor(Path file,CloudRoster.Verified fresh)throws IOException {
        CloudMilestones prior=new CloudMilestones(file,fresh.vault,fresh.epoch,fresh.fingerprint,false,true);
        test(prior.epoch<=fresh.epoch,"Known checkpoint is newer than the proposed invite");
        Map<String,CloudIndex.Checkpoint> compatible=new TreeMap<>();
        for(Map.Entry<String,CloudIndex.Checkpoint> row:prior.heads.entrySet()){
            CloudRoster.Member author=fresh.members.get(row.getKey());
            if(author!=null&&prior.forWriter(author.signingKey,row.getValue().object))compatible.put(row.getKey(),row.getValue());
        }
        return compatible;
    }
    private CloudMilestones(Path file,String vault,long trustedEpoch,String trustedRoster,boolean initialize,
                            boolean allowKnownOlder)throws IOException{
        this.file=file;scope=vault;
        test(scope.matches("[0-9a-f]{32}")&&trustedEpoch>0&&trustedRoster.matches("[0-9a-f]{64}"),"Invalid trusted roster checkpoint");
        if(Files.notExists(file)){
            test(initialize,"Missing trusted checkpoints");
            persist(trustedEpoch,trustedRoster,Collections.emptyMap());
        }
        test(Files.isRegularFile(file)&&Files.size(file)<=MAX_BYTES,"Checkpoint metadata unavailable");
        try(DataInputStream in=new DataInputStream(Files.newInputStream(file))){
            test(in.readInt()==MAGIC&&in.readUTF().equals(scope),"Wrong checkpoint scope");
            epoch=in.readLong();roster=in.readUTF();int n=in.readInt();
            test(epoch>0&&(allowKnownOlder||epoch>=trustedEpoch)&&(epoch!=trustedEpoch||trustedRoster.equals(roster))
                &&roster.matches("[0-9a-f]{64}")&&n>=0&&n<=16,"Stale checkpoint");
            heads=new TreeMap<>();
            for(int i=0;i<n;i++){
                String id=in.readUTF();long seq=in.readLong();String object=in.readUTF();
                checkPoint(id,seq,object);
                test(heads.put(id,new CloudIndex.Checkpoint(seq,object))==null,"Duplicate checkpoint");
            }
            test(in.read()==-1,"Corrupt checkpoint");
        }
    }
    public synchronized long epoch(){return epoch;}
    public synchronized Map<String,CloudIndex.Checkpoint> witnesses(){
        return Collections.unmodifiableMap(new TreeMap<>(heads));
    }
    public synchronized void acceptWitnesses(CloudRoster.Verified verified,Map<String,CloudIndex.Checkpoint> witnessed)throws IOException {
        test(epoch==verified.epoch&&roster.equals(verified.fingerprint),"Wrong witness roster");
        Map<String,CloudIndex.Checkpoint> next=new TreeMap<>(heads);
        for(Map.Entry<String,CloudIndex.Checkpoint> item:witnessed.entrySet()){
            String source=item.getKey();CloudIndex.Checkpoint mark=item.getValue(),before=next.get(source);
            checkPoint(source,mark.sequence,mark.object);
            test(verified.members.containsKey(source)&&forWriter(verified.members.get(source).signingKey,mark.object),
                 "Owner witnessed a foreign source");
            if(before!=null&&before.sequence==mark.sequence)test(before.object.equals(mark.object),"Witness conflicts with local history");
            if(before==null||before.sequence<mark.sequence)next.put(source,mark);
        }
        if(!next.equals(heads)){persist(epoch,roster,next);heads=next;}
    }
    public synchronized CloudIndex.Checkpoint get(String source){return heads.get(source);}
    public synchronized void acceptRoster(CloudRoster.Verified verified)throws IOException{
        test(scope.equals(verified.vault)&&verified.epoch>=epoch&&
                (verified.epoch!=epoch||roster.equals(verified.fingerprint)),"Roster rollback or fork");
        if(epoch==verified.epoch)return;
        Map<String,CloudIndex.Checkpoint> next=new TreeMap<>(heads);
        next.keySet().retainAll(verified.members.keySet());
        for(Map.Entry<String,CloudIndex.Checkpoint> kept:next.entrySet())
            test(forWriter(verified.members.get(kept.getKey()).signingKey,kept.getValue().object),
                 "Changing a signing key requires a new trusted source ID");
        persist(verified.epoch,verified.fingerprint,next);
        epoch=verified.epoch;roster=verified.fingerprint;heads=next;
    }
    public synchronized void acceptHead(CloudRoster.Verified verified,CloudIndex.Head authenticated)throws IOException{
        test(epoch==verified.epoch&&roster.equals(verified.fingerprint)&&verified.members.containsKey(authenticated.source),
             "Source no longer authorized");
        String source=authenticated.source;checkPoint(source,authenticated.sequence,authenticated.object);
        test(forWriter(verified.members.get(source).signingKey,authenticated.object),"Head does not belong to current writer");
        CloudIndex.Checkpoint old=heads.get(source);
        if(old!=null){
            test(authenticated.sequence>=old.sequence,"Manifest rollback");
            if(authenticated.sequence==old.sequence){test(old.object.equals(authenticated.object),"Manifest fork");return;}
        }
        Map<String,CloudIndex.Checkpoint> next=new TreeMap<>(heads);
        next.put(source,new CloudIndex.Checkpoint(authenticated.sequence,authenticated.object));
        persist(epoch,roster,next);heads=next;
    }
    private boolean forWriter(java.security.PublicKey key,String object)throws IOException{
        return object.startsWith("space-v1/"+scope+"/catalog/"+CloudIndex.pin(key)+"/");
    }
    private void checkPoint(String source,long sequence,String object)throws IOException{
        String prefix="space-v1/"+scope+"/catalog/";
        test(source.matches("[0-9a-f]{32}")&&sequence>0&&object.startsWith(prefix)
                &&object.substring(prefix.length()).matches("[0-9a-f]{64}/"+String.format(Locale.ROOT,"%019d",sequence)+"-[0-9a-f]{64}"),
                "Invalid head checkpoint");
    }
    private void persist(long nextEpoch,String nextRoster,Map<String,CloudIndex.Checkpoint> known)throws IOException{
        try{
            Path tmp=Files.createTempFile(file.toAbsolutePath().getParent(),"cloud-milestone-", ".tmp");
            try{
                try(FileOutputStream stream=new FileOutputStream(tmp.toFile()); DataOutputStream out=new DataOutputStream(stream)){
                    out.writeInt(MAGIC);out.writeUTF(scope);out.writeLong(nextEpoch);out.writeUTF(nextRoster);out.writeInt(known.size());
                    for(Map.Entry<String,CloudIndex.Checkpoint> mark:known.entrySet()){
                        out.writeUTF(mark.getKey());out.writeLong(mark.getValue().sequence);out.writeUTF(mark.getValue().object);
                    }
                    out.flush();stream.getFD().sync();
                }
                Files.move(tmp,file,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
                try(java.nio.channels.FileChannel parent=java.nio.channels.FileChannel.open(file.toAbsolutePath().getParent(),StandardOpenOption.READ)){
                    parent.force(true);
                }
            }finally{Files.deleteIfExists(tmp);}
        }catch(IOException failure){throw new IOException("Cannot commit trusted metadata checkpoint",failure);}
    }
}
