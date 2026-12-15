package pro.veor.notes;
import java.util.*;
import android.content.Context;
class SpaceWire {
 SpaceWire(Context c,SpaceHub h,SpaceCode k){}
 void start(){} void close(){} boolean connected(){return true;}
 static class Link {
  String peer,version,name;
  volatile boolean active=true;
  boolean direct=true;
  final List<byte[]> sent=Collections.synchronizedList(new ArrayList<>());
  boolean send(byte[] m){sent.add(m);return true;}
  boolean active(){return active;} boolean direct(){return direct;}void stop(){active=false;}
 }
}
class SpaceService {static void stop(Context c){} static void ensure(Context c){}}
