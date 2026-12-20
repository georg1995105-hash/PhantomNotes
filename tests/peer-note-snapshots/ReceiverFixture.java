package pro.veor.notes;
import android.content.Context;
import android.content.SharedPreferences;
import java.io.*;
import java.nio.file.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
final class SpaceNoteData{static final int ROWS=24,CHARS=4096;}
final class SpaceHub{
  final Context app;SpaceHub(Context a){app=a;}
  final Map<String,String> labels=new ConcurrentHashMap<>();
  final Map<String,Boolean> live=new ConcurrentHashMap<>(),copies=new ConcurrentHashMap<>();
  final Map<String,String> body=new ConcurrentHashMap<>();
  final Map<String,Long> revisions=new ConcurrentHashMap<>();
  volatile String fail="";
  public void signal(){}
  public String self(){return "r";}
  public String exchangeTicket(){return "active";}
  public boolean noteExchangeAllowed(){return true;}
  public Map<String,String> linkedDevices(){return new HashMap<>(labels);}
  public boolean peerNotes(String p){return live.getOrDefault(p,false);}
  public boolean peerAllowsNoteCopies(String p){return peerNotes(p)&&copies.getOrDefault(p,false);}
  private byte[] read(String p,long id,long cursor,long rev)throws IOException{
    ByteArrayOutputStream buf=new ByteArrayOutputStream();
    try(DataOutputStream out=new DataOutputStream(buf)){
      String value=body.get(p);long revision=revisions.getOrDefault(p,1L);
      if(id==0){
        out.writeByte(value==null?0:1);out.writeBoolean(false);
        if(value!=null){out.writeLong(1);out.writeLong(revision);out.writeUTF("Synthetic test");}
      } else {
        if(p.equals(fail)||value==null||rev!=revision)throw new IOException();
        int at=(int)cursor,to=Math.min(value.length(),at+4096);
        out.writeBoolean(to<value.length());out.writeUTF("Synthetic test");out.writeUTF(value.substring(at,to));
      }
    }
    return buf.toByteArray();
  }
  public byte[] readPeerNotes(String p,long id,long c,long rev)throws IOException{
    if(!peerNotes(p))throw new IOException();return read(p,id,c,rev);
  }
  public byte[] readPeerNoteCopies(String p,long id,long c,long rev)throws IOException{
    if(!peerAllowsNoteCopies(p))throw new IOException();return read(p,id,c,rev);
  }
}
/** Exercises the real receiver using a synthetic five-device catalog and in-process Android API stand-ins. */
public class ReceiverFixture {
  private static final class TestContext extends Context {
    final File root;
    final Map<String,SharedPreferences> namespaces=new ConcurrentHashMap<>();
    TestContext(File root){this.root=root;}
    @Override public File getNoBackupFilesDir(){return root;}
    @Override public SharedPreferences getSharedPreferences(String name,int flags){
      return namespaces.computeIfAbsent(name,x->new SharedPreferences());
    }
  }
  static void await(String name,java.util.function.BooleanSupplier check)throws Exception{
    long stop=System.nanoTime()+TimeUnit.SECONDS.toNanos(10);
    while(System.nanoTime()<stop){if(check.getAsBoolean())return;Thread.sleep(25);}
    throw new AssertionError(name);
  }
  static String id(int n){return String.format("%032x",n);}
  public static void main(String[] args)throws Exception{
    File root=new File(args[0]);
    SpaceHub hub=new SpaceHub(new TestContext(root));
    SharedPreferences quarantine=hub.app.getSharedPreferences("space-peer-note-quarantine",Context.MODE_PRIVATE);
    quarantine.edit().putString("unrelated-fixture-preference","preserve").commit();
    for(int i=1;i<=5;i++){
      hub.labels.put(id(i),"Fixture "+i);hub.live.put(id(i),true);hub.copies.put(id(i),i!=5);
      char[] text=new char[9000];Arrays.fill(text,'я');
      hub.body.put(id(i),"synthetic-content-"+i+" "+new String(text));hub.revisions.put(id(i),(long)i);
    }
    SpacePeerNotes receiver=new SpacePeerNotes(hub);
    receiver.changeGroup("synthetic group",id(31));
    for(int i=1;i<=5;i++)receiver.offered(id(i),true,i!=5);
    await("five peers, same local IDs remain separate",()->receiver.list().size()==5);
    if(receiver.get(id(1),1).body.length()!=hub.body.get(id(1)).length())throw new AssertionError("all note pages");
    File dir=new File(root,"space-peer-notes-v1-"+id(31));
    byte[] disk=Files.readAllBytes(new File(dir,id(1)+".notes").toPath());
    if(new String(disk,StandardCharsets.UTF_8).contains("synthetic-content")||new File(dir,id(5)+".notes").exists())
      throw new AssertionError("plaintext or legacy copy on disk");
    hub.live.replaceAll((p,v)->false);
    for(int i=1;i<=5;i++)receiver.disconnected(id(i));
    if(receiver.get(id(1),1)==null||receiver.get(id(5),1)!=null)throw new AssertionError("offline gate");
    SpacePeerNotes restarted=new SpacePeerNotes(hub);restarted.changeGroup("synthetic group",id(31));
    await("restore encrypted copies but not legacy",()->restarted.list().size()==4);
    hub.live.put(id(1),true);hub.revisions.put(id(1),9L);hub.fail=id(1);
    restarted.offered(id(1),true,true);restarted.kick();
    await("old revision hidden even if fresh detail fails",()->restarted.get(id(1),1)==null);
    File revoked=new File(dir,id(2)+".notes");
    byte[] revokedSnapshot=Files.readAllBytes(revoked.toPath());
    hub.copies.put(id(2),false);hub.live.put(id(2),true);restarted.offered(id(2),true,false);
    if(revoked.exists()||restarted.get(id(2),1)!=null)throw new AssertionError("revocation");
    // Simulate an interrupted deletion leaving the old encrypted file on disk.
    Files.write(revoked.toPath(),revokedSnapshot);hub.live.replaceAll((p,v)->false);
    SpacePeerNotes afterRevoke=new SpacePeerNotes(hub);afterRevoke.changeGroup("synthetic group",id(31));
    await("other copies restored, revoked file stays quarantined",()->afterRevoke.get(id(3),1)!=null);
    if(afterRevoke.get(id(2),1)!=null)throw new AssertionError("revoked file restored");
    restarted.changeGroup("", "");
    if(!restarted.list().isEmpty())throw new AssertionError("unpair guard");
    await("unpair deletes encrypted cache",()->!dir.exists());
    if(!"preserve".equals(quarantine.getString("unrelated-fixture-preference","")))throw new AssertionError("unscoped cleanup");
    System.out.println("PASS: five-peer identity, long text, offline restore, no legacy files, withdrawal, revoke quarantine, group cleanup");
    System.exit(0);
  }
}
