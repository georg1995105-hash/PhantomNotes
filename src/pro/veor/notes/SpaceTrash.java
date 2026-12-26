package pro.veor.notes;

import android.content.SharedPreferences;
import java.util.*;

// The source owns its bin. A fresh identifier for every move prevents an old
// "empty bin" action from purging an item restored (or moved again) elsewhere.
final class SpaceTrash {
    private final SharedPreferences prefs;
    private volatile Map<String,String> stamps=new HashMap<>();
    private volatile VisibleBin visibleBin;
    private static final class VisibleBin {
        final SpaceCatalog source;
        final Map<String,String> stampVersion;
        final boolean found;
        VisibleBin(SpaceCatalog source,Map<String,String> stampVersion,boolean found){
            this.source=source;this.stampVersion=stampVersion;this.found=found;
        }
    }
    SpaceTrash(SharedPreferences prefs){
        this.prefs=prefs;
        for(String row:prefs.getStringSet("local-bin",Collections.emptySet())){
            int split=row.lastIndexOf(':');
            if(split>=32&&split+1<row.length()&&row.charAt(32)==':')stamps.put(row.substring(split+1),row.substring(0,split));
        }
    }
    private String binKey(SpaceFile f){
        return SpaceAuto.isFile(f.uri)&&f.id.length()==89&&f.id.charAt(64)=='_'?f.id.substring(0,64):f.id;
    }
    String stamp(SpaceFile f){String v=stamps.get(binKey(f));return v==null?"":v.substring(0,32);}
    // A logical photo ID may be shared between SAF (milliseconds) and MediaStore (seconds).
    // If the original version cannot be confirmed after a rescan, only restore is allowed.
    private String version(SpaceFile f){
        String precise=SpaceAuto.isFile(f.uri)?":"+SpaceCode.hex(SpaceCode.digest(f.uri.toString())):"";
        return ":"+f.date+precise;
    }
    boolean canPurge(SpaceFile f,String expected){
        return !expected.isEmpty()&&(expected+version(f)).equals(stamps.get(binKey(f)));
    }
    Object generation(){return stamps;}
    boolean any(){return !stamps.isEmpty();}
    // Visibility is scoped to the current readable catalogue, not to the
    // advertised peer catalogue. Cache one exact immutable catalogue/stamp
    // snapshot so repeated UI checks do not walk large unchanged file lists.
    boolean hasIn(SpaceCatalog source){
        Map<String,String> version=stamps;
        if(version.isEmpty())return false;
        VisibleBin previous=visibleBin;
        if(previous!=null&&previous.source==source&&previous.stampVersion==version)return previous.found;
        boolean found=false;
        for(SpaceFile f:source.items)if(version.containsKey(binKey(f))){found=true;break;}
        if(stamps==version)visibleBin=new VisibleBin(source,version,found);
        return found;
    }
    void change(SpaceFile file,boolean hide){changeId(binKey(file),hide?SpaceCode.id()+version(file):null);}
    synchronized void changeId(String id,String version){
        Map<String,String> next=new HashMap<>(stamps);
        if(version!=null)next.put(id,version);else next.remove(id);
        Set<String> rows=new HashSet<>();
        for(Map.Entry<String,String> e:next.entrySet())rows.add(e.getValue()+":"+e.getKey());
        if(!prefs.edit().putStringSet("local-bin",rows).commit())throw new IllegalStateException("Cannot persist bin");
        stamps=next;
        visibleBin=null;
    }
}
