package pro.veor.notes;

import android.content.SharedPreferences;
import java.util.*;

/** Small durable display-only labels, separate from evictable catalogue data. */
final class SpacePeerNames {
    private static final int LIMIT=16;
    private final SharedPreferences prefs;
    private boolean writePending;
    SpacePeerNames(SharedPreferences prefs){this.prefs=prefs;}

    private static String binding(String group){
        // Keep both group and exact local routing scope; store neither the
        // clear group code nor any proof/key. Peer names do not grant access.
        return group.isEmpty()?"":SpaceCode.hex(SpaceCode.digest("space/local-peer-names/v1/"+group));
    }
    synchronized Map<String,String> known(String group){
        String scope=binding(group);
        if(scope.isEmpty()||!scope.equals(prefs.getString("group","")))return Collections.emptyMap();
        Map<String,String> result=new HashMap<>();
        for(String entry:prefs.getStringSet("labels",Collections.emptySet())){
            if(result.size()>=LIMIT)break;
            if(entry.length()>33&&entry.charAt(32)==':'){
                String id=entry.substring(0,32),name=entry.substring(33);
                if(valid(id,name))result.put(id,name);
            }
        }
        return result;
    }
    synchronized void remember(String group,String id,String name,boolean fromLive,Set<String> retained){
        if(group.isEmpty()||!valid(id,name))return;
        Map<String,String> existing=new HashMap<>(known(group));
        String prior=existing.get(id);
        if(prior!=null&&(!fromLive||prior.equals(name))){
            if(writePending)persist(group,existing);
            return;
        }
        if(prior==null&&existing.size()>=LIMIT){
            if(!fromLive)return;
            for(String stale:new TreeSet<>(existing.keySet())){
                if(!retained.contains(stale)){
                    existing.remove(stale);
                    break;
                }
            }
            if(existing.size()>=LIMIT)return;
        }
        existing.put(id,name);
        persist(group,existing);
    }
    private void persist(String group,Map<String,String> existing){
        Set<String> labels=new HashSet<>();
        for(Map.Entry<String,String> pair:existing.entrySet())labels.add(pair.getKey()+":"+pair.getValue());
        // This bounded ledger is updated only when a label changes. A
        // successful handshake must survive immediate process termination.
        writePending=!prefs.edit().putString("group",binding(group)).putStringSet("labels",labels).commit();
    }
    private static boolean valid(String id,String name){
        return id.matches("[0-9a-f]{32}")&&!name.trim().isEmpty()&&name.length()<=128&&name.indexOf('\0')<0;
    }
}
