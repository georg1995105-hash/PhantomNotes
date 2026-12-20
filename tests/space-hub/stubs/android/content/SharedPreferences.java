package android.content;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
public class SharedPreferences {
 private final Map<String,Object> map=new ConcurrentHashMap<>();
 public boolean failNextCommit;
 public Map<String,?> getAll(){return new HashMap<>(map);}
 public String getString(String k,String d){return (String)map.getOrDefault(k,d);}
 public boolean getBoolean(String k,boolean d){return (Boolean)map.getOrDefault(k,d);}
 public int getInt(String k,int d){return (Integer)map.getOrDefault(k,d);}
 @SuppressWarnings("unchecked")
 public Set<String> getStringSet(String k,Set<String> d){return (Set<String>)map.getOrDefault(k,d);}
 public Editor edit(){return new Editor();}
 public class Editor {
  private final Map<String,Object> updated=new HashMap<>();
  public Editor remove(String key){updated.put(key,null);return this;}
  public Editor putString(String k,String d){updated.put(k,d);return this;}
  public Editor putBoolean(String k,boolean d){updated.put(k,d);return this;}
  public Editor putInt(String k,int d){updated.put(k,d);return this;}
  public Editor putStringSet(String k,Set<String> d){updated.put(k,new HashSet<>(d));return this;}
  public void apply(){synchronized(map){updated.forEach((key,value)->{if(value==null)map.remove(key);else map.put(key,value);});}}
  // Android writes memory first; disk can still report failure.
  public boolean commit(){apply();boolean ok=!failNextCommit;failNextCommit=false;return ok;}
 }
}
