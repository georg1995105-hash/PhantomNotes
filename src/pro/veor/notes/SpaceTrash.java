package pro.veor.notes;

import android.content.SharedPreferences;
import java.util.*;

// The source owns its bin. A fresh identifier for every move prevents an old
// "empty bin" action from purging an item restored (or moved again) elsewhere.
final class SpaceTrash {
    private final SharedPreferences prefs;
    private volatile Map<String,String> stamps=new HashMap<>();
    SpaceTrash(SharedPreferences prefs){
        this.prefs=prefs;
        for(String row:prefs.getStringSet("local-bin",Collections.emptySet())){
            int split=row.lastIndexOf(':');
            if(split>=32&&split+1<row.length()&&row.charAt(32)==':')stamps.put(row.substring(split+1),row.substring(0,split));
        }
    }
    String stamp(SpaceFile f){String v=stamps.get(f.id);return v==null?"":v.substring(0,32);}
    // A logical photo ID may be shared between SAF (milliseconds) and MediaStore (seconds).
    // If the original version cannot be confirmed after a rescan, only restore is allowed.
    boolean canPurge(SpaceFile f,String expected){
        return !expected.isEmpty()&&(expected+":"+f.date).equals(stamps.get(f.id));
    }
    boolean any(){return !stamps.isEmpty();}
    void change(SpaceFile file,boolean hide){changeId(file.id,hide?SpaceCode.id()+":"+file.date:null);}
    synchronized void changeId(String id,String version){
        Map<String,String> next=new HashMap<>(stamps);
        if(version!=null)next.put(id,version);else next.remove(id);
        Set<String> rows=new HashSet<>();
        for(Map.Entry<String,String> e:next.entrySet())rows.add(e.getValue()+":"+e.getKey());
        if(!prefs.edit().putStringSet("local-bin",rows).commit())throw new IllegalStateException("Cannot persist bin");
        stamps=next;
    }
}
