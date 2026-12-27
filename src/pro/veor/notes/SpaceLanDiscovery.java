package pro.veor.notes;

import android.content.Context;
import android.net.wifi.WifiManager;
import android.os.SystemClock;
import java.io.Closeable;
import java.io.IOException;
import java.net.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.BiConsumer;

/** Small LAN-only multicast-independent rendezvous, owned by existing SpaceWire ON lifecycle. */
final class SpaceLanDiscovery implements Closeable {
    // Separate Notes-only UDP port, not a TCP port scan or any external service.
    static final int PORT=48271;
    private static final long NONCE_TTL=30000, REPLY_GAP=2000;
    private final Context app; private final SpaceCode code; private final String self;
    private final BiConsumer<String,InetSocketAddress> found;
    private final List<Channel> channels=new CopyOnWriteArrayList<>();
    private final LinkedHashMap<String,Long> nonces=new LinkedHashMap<>();
    private final LinkedHashMap<String,Long> replies=new LinkedHashMap<>();
    private volatile boolean closed; private int listenerPort;
    private WifiManager.MulticastLock lock;
    private long lastQuery=Long.MIN_VALUE/2;
    private static final class Channel {
        final SpaceLanRoutes.Route route;final DatagramSocket socket;
        Channel(SpaceLanRoutes.Route r,DatagramSocket s){route=r;socket=s;}
    }
    SpaceLanDiscovery(Context app,SpaceCode code,String self,BiConsumer<String,InetSocketAddress> found){
        this.app=app;this.code=code;this.self=self;this.found=found;
    }
    synchronized void start(int port,Executor executor,List<SpaceLanRoutes.Route> routes){
        if(closed||listenerPort!=0||port<1)return;
        listenerPort=port; boolean wifi=false;
        for(SpaceLanRoutes.Route route:routes){
            if(channels.size()>=2)break;
            DatagramSocket socket=null;
            try{
                socket=new DatagramSocket(null);socket.setReuseAddress(true);socket.setBroadcast(true);
                route.net.bindSocket(socket);socket.bind(new InetSocketAddress(PORT));socket.setSoTimeout(1000);
                Channel c=new Channel(route,socket);channels.add(c);
                try{executor.execute(()->receive(c));}
                catch(RejectedExecutionException full){channels.remove(c);socket.close();continue;}
                wifi|=route.wifi;
            }catch(Exception unavailable){if(socket!=null)socket.close();}
        }
        if(wifi&&!closed)try{
            WifiManager manager=app.getSystemService(WifiManager.class);
            if(manager!=null){lock=manager.createMulticastLock("notes-local-rendezvous");lock.setReferenceCounted(false);lock.acquire();}
        }catch(RuntimeException unavailable){lock=null;}
    }
    synchronized void query(){
        long now=SystemClock.elapsedRealtime();
        if(closed||listenerPort==0||now-lastQuery<1000)return;
        lastQuery=now;
        for(Channel c:channels)send(c,true,c.route.broadcast);
    }
    private void send(Channel c,boolean query,InetAddress target){
        if(closed)return;
        try{
            byte[] packet=SpaceLanBeacon.encode(code,query,self,listenerPort,SpaceCode.id(),c.route.ip);
            c.socket.send(new DatagramPacket(packet,packet.length,target,PORT));
        }catch(Exception unavailable){}
    }
    private synchronized boolean fresh(SpaceLanBeacon b){
        long now=SystemClock.elapsedRealtime();
        nonces.entrySet().removeIf(e->now-e.getValue()>NONCE_TTL);
        String key=b.session+":"+b.nonce;
        if(nonces.containsKey(key)||nonces.size()>=128)return false;
        nonces.put(key,now);return true;
    }
    private synchronized boolean reply(SpaceLanBeacon b){
        long now=SystemClock.elapsedRealtime();
        replies.entrySet().removeIf(e->now-e.getValue()>NONCE_TTL);
        Long previous=replies.get(b.session);
        if(previous!=null&&now-previous<REPLY_GAP||previous==null&&replies.size()>=16)return false;
        replies.put(b.session,now);return true;
    }
    private void receive(Channel c){
        byte[] buffer=new byte[SpaceLanBeacon.MAX+1];
        while(!closed&&!c.socket.isClosed())try{
            DatagramPacket packet=new DatagramPacket(buffer,buffer.length);
            c.socket.receive(packet);
            InetAddress source=packet.getAddress();
            if(closed||packet.getPort()!=PORT||!c.route.contains(source))continue;
            SpaceLanBeacon b=SpaceLanBeacon.decode(code,buffer,packet.getLength(),source);
            if(b==null||self.equals(b.session)||!fresh(b))continue;
            found.accept(b.session,new InetSocketAddress(source,b.port));
            // One bounded response to a valid same-subnet group query; never
            // reflect to an arbitrary port or untrusted endpoint.
            if(b.query&&reply(b))send(c,false,source);
        }catch(SocketTimeoutException ignored){}
         catch(IOException failure){break;}
         catch(RuntimeException invalid){}
        c.socket.close();channels.remove(c);
    }
    @Override public synchronized void close(){
        closed=true;
        for(Channel channel:channels)channel.socket.close();
        channels.clear();nonces.clear();replies.clear();
        if(lock!=null)try{lock.release();}catch(RuntimeException ignored){}
        lock=null;
    }
}
