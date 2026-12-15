package android.content;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
public class SharedPreferences {
 private final Map<String,Object> map=new ConcurrentHashMap<>();
 public String getString(String k,String d){return (String)map.getOrDefault(k,d);}
 public boolean getBoolean(String k,boolean d){return (Boolean)map.getOrDefault(k,d);}
 public int getInt(String k,int d){return (Integer)map.getOrDefault(k,d);}
 @SuppressWarnings("unchecked")
 public Set<String> getStringSet(String k,Set<String> d){return (Set<String>)map.getOrDefault(k,d);}
 public Editor edit(){return new Editor();}
 public class Editor {
  public Editor remove(String key){map.remove(key);return this;}
  public Editor putString(String k,String d){map.put(k,d);return this;}
  public Editor putBoolean(String k,boolean d){map.put(k,d);return this;}
  public Editor putInt(String k,int d){map.put(k,d);return this;}
  public Editor putStringSet(String k,Set<String> d){map.put(k,new HashSet<>(d));return this;}
  public void apply(){} public boolean commit(){return true;}
 }
}
