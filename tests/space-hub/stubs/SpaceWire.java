package pro.veor.notes;
import java.util.*;
import android.content.Context;
class SpaceWire {
 SpaceWire(Context c,SpaceHub h,SpaceCode k){}
 void start(){} void close(){} boolean connected(){return true;}
 static void clearHints(Context c){}
 static class Link {
  String peer,version,name;
  volatile boolean active=true;
  boolean direct=true;
  final List<byte[]> sent=Collections.synchronizedList(new ArrayList<>());
  interface Target {void deliver(byte[] data)throws java.io.IOException;}
  final String local=SpaceCode.id(),other=SpaceCode.id();
  Target target;
  boolean send(byte[] m){
   if(!active)return false;
   sent.add(m);
   try{if(target!=null)target.deliver(m);return true;}catch(java.io.IOException e){throw new AssertionError(e);}
  }
  boolean active(){return active;} boolean direct(){return direct;}void stop(){active=false;}
  boolean acceptsPeer(String stable){return true;} void confirmedPeer(String stable){}
 }
}
class SpaceService {
 static volatile int starts,stops;
 static void stop(Context c){stops++;}
 static void ensure(Context c){starts++;}
}
