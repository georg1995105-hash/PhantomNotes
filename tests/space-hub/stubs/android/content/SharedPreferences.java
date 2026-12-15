package android.content;
import java.util.Set;
public class SharedPreferences {
 public String getString(String k,String d){return d;}
 public boolean getBoolean(String k,boolean d){return d;}
 public Set<String> getStringSet(String k,Set<String> d){return d;}
 public Editor edit(){return new Editor();}
 public static class Editor {
  public Editor remove(String key){return this;}
  public Editor putString(String k,String d){return this;}
  public Editor putBoolean(String k,boolean d){return this;}
  public Editor putStringSet(String k,Set<String> d){return this;}
  public void apply(){} public boolean commit(){return true;}
 }
}
