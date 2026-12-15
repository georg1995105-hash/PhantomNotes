package pro.veor.notes;

import java.io.IOException;
import java.util.*;

/** Read-only ingestion seam for a verified enrollment. No network or original
 * reads on the UI thread, no public/static credential configuration. */
final class SpaceCloudCatalog {
    interface Read {
        // Captured immutable content token, with vault/roster epoch and revision.
        String token();
        boolean current();
        boolean online(); // viewer has internet, independent of source presence
        byte[] expectedHash()throws IOException;
        byte[] read(long offset,int count)throws IOException;
        default Session open()throws IOException{return this::read;}
    }
    interface Session extends AutoCloseable {
        byte[] read(long offset,int count)throws IOException;
        @Override default void close(){}
    }
    private Map<String,SpaceFile> rows=Collections.emptyMap();
    private Map<String,String> labels=Collections.emptyMap();
    private Object group;
    private static String key(String node,String file){return node+":"+file;}

    synchronized void publish(Object scope,List<SpaceFile> next,Map<String,String> names){
        if(scope==null||next.size()>50_000||names.size()>16)throw new IllegalArgumentException("Invalid cloud catalog scope");
        Map<String,SpaceFile> checked=new LinkedHashMap<>();
        for(SpaceFile f:next){
            if(f.cloud==null||f.local||!names.containsKey(f.device))
                throw new IllegalArgumentException("Invalid cloud catalog row");
            String id=key(f.device,f.id);
            SpaceFile prior=rows.get(id);
            if(Objects.equals(scope,group)&&prior!=null&&prior.cloud.current()&&prior.cloud.token().equals(f.cloud.token())){
                // Equal-content refresh leaves attached selectors and open viewers alive.
                f=f.withCloud(prior.cloud);
            }
            if(checked.put(id,f)!=null)throw new IllegalArgumentException("Ambiguous cloud catalog");
        }
        rows=Collections.unmodifiableMap(checked);
        labels=Collections.unmodifiableMap(new LinkedHashMap<>(names));
        group=scope;
    }
    synchronized Map<String,String> labels(){return labels;}
    synchronized List<SpaceFile> rows(){return new ArrayList<>(rows.values());}
    synchronized SpaceFile lookup(String node,String id){
        return rows.get(key(node,id));
    }
    synchronized boolean hasVersion(String node,String id,String token){
        SpaceFile now=lookup(node,id);return now!=null&&now.cloud.token().equals(token);
    }
    synchronized boolean current(SpaceFile f){
        SpaceFile now=lookup(f.device,f.id);
        return f.cloud!=null&&now!=null&&now.cloud==f.cloud&&now.cloud.current();
    }
    synchronized void clear(Object scope){
        if(scope==null||scope==group){
            group=null;rows=Collections.emptyMap();labels=Collections.emptyMap();
        }
    }
}
