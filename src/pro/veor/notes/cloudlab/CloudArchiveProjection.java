package pro.veor.notes.cloudlab;

import java.io.IOException;
import java.util.*;
import java.util.function.BooleanSupplier;
import static pro.veor.notes.cloudlab.PackedFiles.test;

/** Independent read side of both enrolled roles. Never stages or puts objects. */
public final class CloudArchiveProjection {
    public static final class Entry {
        public final String author;
        public final CloudIndex.Row row;
        private Entry(String author,CloudIndex.Row row){this.author=author;this.row=row;}
    }
    public final Map<String,String> labels;
    public final List<Entry> items;
    public final long logicalBytes;
    private CloudArchiveProjection(Map<String,String> names,List<Entry> items,long logical){
        this.labels=Collections.unmodifiableMap(names);this.items=Collections.unmodifiableList(items);this.logicalBytes=logical;
    }
    public static CloudArchiveProjection read(CloudIndex index,CloudRoster.Verified trust,CloudMilestones high,
                                              BooleanSupplier alive)throws IOException {
        test(high.epoch()==trust.epoch,"Stale archive checkpoint authority");
        List<Entry> items=new ArrayList<>();Map<String,String> labels=new LinkedHashMap<>();
        long logical=0;
        for(CloudRoster.Member author:trust.members.values()){
            CloudIndex.guard(alive);
            if(author.reservedBytes<=0)continue;
            labels.put(author.device,author.name);
            CloudIndex.Head trusted=index.latest(author.device,author.signingKey,high.get(author.device),alive);
            if(trusted==null)continue;
            high.acceptHead(trust,trusted);
            for(CloudIndex.Row row:trusted.rows){
                CloudIndex.guard(alive);
                test(items.size()<50_000,"Cloud catalog limit exceeded");
                logical=Math.addExact(logical,row.size);
                items.add(new Entry(author.device,row));
            }
        }
        CloudIndex.guard(alive);return new CloudArchiveProjection(labels,items,logical);
    }
}
