package pro.veor.notes.cloudlab;

import java.io.IOException;
import java.security.PublicKey;
import java.util.*;

/** In-memory, read-only projection of authenticated Vault manifests.
 * Transport, cache policy and Android integration are outside this module. */
public final class SharedCatalog {
    private static final int SOURCES=16,ROW_LIMIT=50_000;
    private static final class Bound {
        final Member member;
        Vault.Head verified;
        Map<String,Vault.Entry> index=Collections.emptyMap();
        Bound(Member member){this.member=member;}
    }
    static final class Member {
        final String device, label;
        final PublicKey signingKey;
        Member(String device,String label,PublicKey signingKey){
            this.device=device;this.label=label;this.signingKey=signingKey;
        }
    }

    /** Snapshot projection contains metadata, not media URIs, tokens or local paths.
     * row.revision is a versioned *handle*, not a sorting/touch identity. */
    public static final class Row {
        public final String source,id,revision,name,mime,path,contentToken;
        public final long size,date;
        public final boolean sourceOnline;
        private final long rosterEpoch;
        private final SharedCatalog origin;
        private final Vault.Entry version;
        private Row(SharedCatalog origin,long epoch,String source,Vault.Entry f,boolean sourceOnline){
            this.origin=origin;this.version=f;this.rosterEpoch=epoch;this.source=source;this.id=f.id;this.revision=f.revision;
            this.name=f.name;this.mime=f.mime;this.path=f.path;this.size=f.size;this.date=f.modified;
            this.sourceOnline=sourceOnline;
            this.contentToken=origin.vaultId+":"+epoch+":"+f.representation;
        }
    }
    public static final class Snapshot {
        public final List<Row> rows;
        public final Map<String,String> labels;
        private Snapshot(List<Row> rows,Map<String,String> labels){
            this.rows=Collections.unmodifiableList(rows);this.labels=Collections.unmodifiableMap(labels);
        }
    }
    private final String vaultId;
    private final Vault vault;
    private final Map<String,Bound> roster=new TreeMap<>();
    private final Set<String> removedPins=new HashSet<>();
    private boolean closed;
    private long epoch;
    SharedCatalog(Vault vault,String vaultId,long epoch,List<Member> freshlyVerifiedRoster)throws IOException {
        this.vault=Objects.requireNonNull(vault);
        this.vaultId=Objects.requireNonNull(vaultId);
        replaceRoster(epoch,freshlyVerifiedRoster);
    }
    /** Call only with an owner-authenticated roster from pairing, not from LIST or HELLO.
     * A membership change strictly invalidates stale reader snapshots and requests.
     * This prototype fails closed: any removed key drops that namespace immediately. */
    synchronized void replaceRoster(long version,List<Member> freshlyVerified)throws IOException {
        if(closed||version<=epoch||freshlyVerified.size()>SOURCES)throw new IOException("Stale or invalid trust roster");
        Map<String,Bound> next=new TreeMap<>();Set<String> keys=new HashSet<>();
        for(Member m:freshlyVerified){
            if(m.device==null||!m.device.matches("[a-f0-9]{32}")||m.label==null||m.label.isEmpty()||m.label.length()>128
                    ||m.label.matches("(?s).*\\p{Cntrl}.*"))throw new IOException("Invalid roster entry");
            String pin=Vault.fingerprint(m.signingKey);
            if(next.containsKey(m.device)||!keys.add(pin)||removedPins.contains(pin))
                throw new IOException("Ambiguous or retired roster identity");
            Bound old=roster.get(m.device);
            // Preserve a verified head when the signing key survives the roster update,
            // but replace the bound label and let any in-flight refresh restart.
            Bound current=new Bound(m);
            if(old!=null&&Arrays.equals(m.signingKey.getEncoded(),old.member.signingKey.getEncoded())){
                current.verified=old.verified;
                current.index=old.index;
            }
            next.put(m.device,current);
        }
        Set<String> retired=new HashSet<>();
        for(Bound old:roster.values()){
            Bound again=next.get(old.member.device);
            String pin=Vault.fingerprint(old.member.signingKey);
            if(again==null||!pin.equals(Vault.fingerprint(again.member.signingKey))){
                if(keys.contains(pin))throw new IOException("Signer cannot change source identity");
                retired.add(pin);
            }
        }
        if(removedPins.size()+retired.size()>256)throw new IOException("Create a new trusted group");
        removedPins.addAll(retired);
        roster.clear();roster.putAll(next);epoch=version;
    }
    /** /catalog LIST is only a discovery mechanism. The vault checks group+signer,
     * sequence, content addresses, signatures, AEAD and duplicate file IDs. */
    void refresh(String device)throws IOException {
        final Bound member;
        final long initialEpoch;
        final Vault.Head prior;
        synchronized(this){
            member=roster.get(device);
            if(closed||member==null)throw new IOException("Unknown/revoked source");
            prior=member.verified;initialEpoch=epoch;
        }
        Vault.Head head=vault.latest(member.member.signingKey,prior);
        if(head==null||head==prior)return;
        if(!head.isFrom(vaultId,member.member.signingKey))throw new IOException("Wrong vault or writer");
        Map<String,Vault.Entry> index=new TreeMap<>();
        for(Vault.Entry e:head.files)index.put(e.id,e);
        synchronized (this){
            if(closed||epoch!=initialEpoch||member!=roster.get(device)||prior!=member.verified)
                throw new IOException("Catalogue changed during refresh");
            // Do not publish a truncated index or an unverified partial list.
            int total=index.size();
            for(Bound other:roster.values())if(other!=member)total+=other.index.size();
            if(total>ROW_LIMIT)throw new IOException("Catalog needs pagination");
            member.verified=head;member.index=Collections.unmodifiableMap(index);
        }
    }
    public synchronized Snapshot snapshot(Set<String> liveOriginals){
        List<Row> rows=new ArrayList<>();Map<String,String> labels=new LinkedHashMap<>();
        for(Bound entry:roster.values())if(entry.verified!=null){
            Member m=entry.member;
            labels.put(m.device,m.label);
            for(Vault.Entry e:entry.index.values())rows.add(new Row(this,epoch,m.device,e,liveOriginals.contains(m.device)));
        }
        return new Snapshot(rows,labels);
    }
    private synchronized Vault.Entry current(Row row,boolean internet)throws IOException {
        Bound source=roster.get(row.source);
        if(closed||!internet||row.origin!=this||row.rosterEpoch!=epoch||source==null)throw new IOException("Access unavailable");
        Vault.Entry f=source.index.get(row.id);
        if(!row.version.sameVersion(f))throw new IOException("Version unavailable");
        return f;
    }
    /** No local MediaStore, attachment, or full-file writer. Only bounded authenticated memory.
     * The Android caller would re-check policy at consumption and never log or persist the bytes. */
    public byte[] read(Row row,long offset,int length,boolean internet)throws IOException {
        Vault.Entry selected=current(row,internet);
        byte[] data=vault.range(selected,offset,length);
        try {
            if(!selected.sameVersion(current(row,internet)))throw new IOException("Catalogue changed during read");
            return data;
        }catch(IOException revoked){Arrays.fill(data,(byte)0);throw revoked;}
    }
    public synchronized void close(){
        closed=true;roster.clear();
    }
}
