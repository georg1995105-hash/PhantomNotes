package pro.veor.notes.cloudlab;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Proposed scale-plan math only. Vault v1 still puts one blob per chunk.
 * To become a wire format, the signed descriptors must bind every range hash. */
final class PackPlan {
    static final int BLOCKS_PER_PACK=32;
    static final int OVERHEAD=Vault.NONCE+Vault.TAG;
    static final long ENCODED_BLOCK=Vault.CHUNK+OVERHEAD;
    static final int ROOT_REF_BUDGET=384;
    static final int SHARD_LIMIT=512*1024;
    private static long ceil(long n,long d){return n/d+(n%d==0?0:1);}
    static long blocks(long length){checkLength(length);return ceil(length,Vault.CHUNK);}
    static long packs(long length){return ceil(blocks(length),BLOCKS_PER_PACK);}
    static long bytes(long length){return length+blocks(length)*OVERHEAD;}
    static long digestBytes(long length){return 32*(blocks(length)+packs(length));}
    static void checkLength(long n){
        if(n<0||n>Vault.FILE_LIMIT)throw new IllegalArgumentException("Invalid logical file size");
    }
    static final class Span {
        final long pack,first,last; // inclusive HTTP bytes of one encrypted block
        Span(long pack,long first,long last){this.pack=pack;this.first=first;this.last=last;}
    }
    static Span span(long size,long block){
        if(block<0||block>=blocks(size))throw new IllegalArgumentException("Invalid block");
        long count=Math.min(Vault.CHUNK,size-block*Vault.CHUNK);
        long first=(block%BLOCKS_PER_PACK)*ENCODED_BLOCK;
        return new Span(block/BLOCKS_PER_PACK,first,first+count+OVERHEAD-1);
    }
    /** Forecast for a full, bounded set of catalog shards; descriptors are separate
     * per-file objects. Actual serializers enforce bytes, never estimated count. */
    static List<Integer> catalogShards(int entryCount){
        if(entryCount<0||entryCount>50000)throw new IllegalArgumentException("Invalid catalog count");
        final int per=SHARD_LIMIT/ROOT_REF_BUDGET;
        List<Integer> used=new ArrayList<>();
        for(int i=entryCount;i>0;i-=per)used.add(Math.min(per,i)*ROOT_REF_BUDGET);
        return Collections.unmodifiableList(used);
    }
}
