package pro.veor.notes;

import android.content.Context;
import android.net.nsd.*;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import okhttp3.*;
import okio.ByteString;

// Discovery exposes a random session name. A peer first proves knowledge of the group key.
// A relay can forward opaque frames, but is never given the encryption key or catalog.
final class SpaceWire implements Closeable {
    private static final String TYPE="_vnotes._tcp.";
    private static final int MAX=400000;
    private static final OkHttpClient HTTP=new OkHttpClient.Builder().connectTimeout(10,TimeUnit.SECONDS)
        .pingInterval(30,TimeUnit.SECONDS).followRedirects(false).followSslRedirects(false).build();
    private final SpaceHub hub;
    private final Context app;
    private final SpaceCode code;
    private final NsdManager nsd;
    private final ScheduledThreadPoolExecutor clock=new ScheduledThreadPoolExecutor(1);
    private final ThreadPoolExecutor io=new ThreadPoolExecutor(0,20,20,TimeUnit.SECONDS,new SynchronousQueue<>());
    private final String lanId=SpaceCode.id();
    private final SpaceLanHints hints;
    private final SpaceLanDiscovery lan;
    private final boolean useNsd,useUdp;
    private static final long UDP_TTL=TimeUnit.SECONDS.toNanos(30);
    private static final long DIAL_GRACE=TimeUnit.SECONDS.toNanos(2);
    private static final class Endpoint {
        final InetSocketAddress address; final boolean nsd; final long expires,seen;
        Endpoint(InetSocketAddress a,boolean nsd,long expires,long seen){address=a;this.nsd=nsd;this.expires=expires;this.seen=seen;}
    }
    private final Map<String,Endpoint> found=new ConcurrentHashMap<>();
    private final Set<String> attempting=ConcurrentHashMap.newKeySet();
    private final Set<InetSocketAddress> attemptingAddresses=ConcurrentHashMap.newKeySet();
    private final Map<String,Long> attemptedAt=new HashMap<>();
    private final Set<Link> links=ConcurrentHashMap.newKeySet();
    // Only the clock executor changes NSD queue/listeners and resolver tokens.
    private final Map<String,NsdServiceInfo> knownNsd=new LinkedHashMap<>();
    private final Map<String,NsdServiceInfo> pending=new LinkedHashMap<>();
    private final Map<String,Integer> resolveRetries=new HashMap<>();
    private volatile NsdManager.RegistrationListener registration;
    private volatile NsdManager.DiscoveryListener discovery;
    private String resolving;
    private long generation,resolveToken,discoveryStarted;
    private int discoveryRestarts;
    private volatile List<SpaceLanRoutes.Route> localRoutes=Collections.emptyList();
    private volatile ServerSocket listener;
    private volatile Relay relay;
    private volatile boolean closed;
    private int delay=1;
    SpaceWire(Context c,SpaceHub h,SpaceCode k){this(c,h,k,true,true);}
    /** Test/transport seam suppresses only announcements; real TCP proof and HELLO are always used. */
    SpaceWire(Context c,SpaceHub h,SpaceCode k,boolean nsdEnabled,boolean udpEnabled){
        hub=h;code=k;app=c.getApplicationContext();nsd=(NsdManager)c.getSystemService(Context.NSD_SERVICE);
        useNsd=nsdEnabled;useUdp=udpEnabled;
        hints=new SpaceLanHints(app,k);
        lan=new SpaceLanDiscovery(app,k,lanId,(id,address)->post(()->recordEndpoint(id,address,false)));
    }
    static void clearHints(Context app){SpaceLanHints.clear(app);}
    private void post(Runnable work){
        if(!closed)try{clock.execute(()->{if(!closed)work.run();});}catch(RejectedExecutionException ignored){}
    }
    private SpaceLanRoutes.Route localRoute(InetAddress peer){
        for(SpaceLanRoutes.Route r:localRoutes)if(r.contains(peer))return r;
        return null;
    }
    private boolean directOnline(){
        for(Link l:links)if(l.socket!=null&&l.peer!=null&&l.active())return true;
        return false;
    }
    private boolean sessionOnline(String id){
        for(Link l:links)if(l.peer!=null&&l.active()&&id.equals(l.remoteLanId))return true;
        return false;
    }
    private boolean peerOnline(String peer){
        for(Link l:links)if(l.socket!=null&&l.active()&&peer.equals(l.peer))return true;
        return false;
    }
    private void queryIfNeeded(){
        if(!useUdp||closed)return;
        if(!directOnline()){lan.query();return;}
        for(String peer:hints.known().keySet())if(!peerOnline(peer)){lan.query();return;}
    }
    void start(){
        clock.scheduleWithFixedDelay(()->{
            if(closed)return;
            try{
                if(listener==null)startLan();
                if(useNsd&&nsd!=null&&listener!=null){
                    if(registration==null)registerLan();
                    if(directOnline())discoveryRestarts=0;
                    if(discovery!=null&&!directOnline()&&discoveryRestarts<2&&System.nanoTime()-discoveryStarted>TimeUnit.SECONDS.toNanos(24)){
                        discoveryRestarts++;restartDiscovery();
                    }
                    if(discovery==null)startDiscovery();
                    resolve();
                }
                long now=System.nanoTime();
                found.entrySet().removeIf(e->e.getValue().expires<now);
                for(Map.Entry<String,InetSocketAddress> e:hints.known().entrySet())attemptHint(e.getKey(),e.getValue());
                for(Map.Entry<String,Endpoint> e:found.entrySet())attemptLan(e.getKey(),e.getValue());
                queryIfNeeded();
            }catch(Exception ignored){}
        },0,6,TimeUnit.SECONDS);
        if(!code.host.isEmpty())clock.execute(this::connect);
        clock.scheduleWithFixedDelay(()->{
            for(Link link:links)if(link.socket!=null){
                if(link.pinging){link.stop();continue;}
                link.pinging=true;
                try{io.execute(()->{try{link.send(new byte[]{0});}finally{link.pinging=false;}});}
                catch(RejectedExecutionException ex){link.pinging=false;}
            }
        },15,15,TimeUnit.SECONDS);
    }
    private void rememberEndpoint(Link l,InetSocketAddress endpoint){
        if(!closed&&l.socket!=null&&l.peer!=null&&l.active()&&endpoint!=null&&
           endpoint.getAddress()!=null&&endpoint.getAddress().equals(l.socket.getInetAddress())&&
           localRoute(endpoint.getAddress())!=null)hints.remember(l.peer,endpoint);
    }
    private void recordEndpoint(String id,InetSocketAddress address,boolean dns){
        if(closed||!id.matches("[0-9a-f]{32}")||lanId.equals(id)||address==null||address.getAddress()==null||
           address.getPort()<1||address.getAddress().isLoopbackAddress()||
           address.getAddress().isAnyLocalAddress()||address.getAddress().isMulticastAddress())return;
        if(!dns&&localRoute(address.getAddress())==null)return;
        long now=System.nanoTime();
        found.entrySet().removeIf(e->e.getValue().expires<now);
        Endpoint old=found.get(id);
        if(old==null&&found.size()>=64)return;
        // A fresh authenticated UDP hint can recover a moved address even when
        // DNS-SD retains stale data; mDNS is still a valid discovery transport.
        boolean same=old!=null&&old.address.equals(address);
        boolean mdns=dns||same&&old.nsd;
        long first=same?old.seen:now;
        Endpoint value=new Endpoint(address,mdns,mdns?Long.MAX_VALUE:now+UDP_TTL,first);
        found.put(id,value);
        for(Link link:links)if(id.equals(link.remoteLanId))rememberEndpoint(link,address);
        attemptLan(id,value);
        if(!same&&lanId.compareTo(id)>=0)try{
            clock.schedule(()->{Endpoint v=found.get(id);if(v!=null)attemptLan(id,v);},2,TimeUnit.SECONDS);
        }catch(RejectedExecutionException ignored){}
    }
    private void attemptLan(String id,Endpoint e){
        if(closed||e.expires<System.nanoTime()||sessionOnline(id))return;
        // Smaller session normally dials. If only the other side received
        // an announcement, its bounded grace fallback still establishes LAN.
        if(lanId.compareTo(id)>=0&&System.nanoTime()-e.seen<DIAL_GRACE)return;
        dial("lan:"+id,id,null,e.address,!e.nsd);
    }
    private void attemptHint(String peer,InetSocketAddress address){
        if(closed||peerOnline(peer)||localRoute(address.getAddress())==null)return;
        // Never require an old random lanId after a process restart. The
        // decrypted stable HELLO must instead match the remembered peer.
        dial("peer:"+peer,null,peer,address,true);
    }
    private void dial(String key,String expectedSession,String expectedPeer,InetSocketAddress address,boolean strictLocal){
        long now=System.nanoTime();
        Long previous=attemptedAt.get(key);
        if(previous!=null&&now-previous<TimeUnit.SECONDS.toNanos(2))return;
        if(attemptedAt.size()>=128&&!attemptedAt.containsKey(key)){
            attemptedAt.entrySet().removeIf(e->now-e.getValue()>TimeUnit.SECONDS.toNanos(30));
            if(attemptedAt.size()>=128)return;
        }
        if(!attempting.add(key))return;
        if(!attemptingAddresses.add(address)){attempting.remove(key);return;}
        attemptedAt.put(key,now);
        try{io.execute(()->direct(new Socket(),key,expectedSession,expectedPeer,address,strictLocal));}
        catch(RejectedExecutionException full){attempting.remove(key);attemptingAddresses.remove(address);}
    }
    private synchronized void startLan()throws IOException{
        if(closed)return;
        localRoutes=SpaceLanRoutes.local(app);
        int preferred=hints.preferred();
        ServerSocket bound=new ServerSocket();
        try{bound.setReuseAddress(true);bound.bind(new InetSocketAddress(preferred),12);}
        catch(IOException unavailable){
            bound.close();bound=new ServerSocket();bound.setReuseAddress(true);
            try{bound.bind(new InetSocketAddress(0),12);}catch(IOException failed){bound.close();throw failed;}
        }
        final ServerSocket server=bound;
        listener=server;hints.localPort(server.getLocalPort());
        try{io.execute(()->{
            while(!closed)try{
                Socket incoming=server.accept();
                try{io.execute(()->direct(incoming,null,null,null,null,false));}
                catch(RejectedExecutionException ex){incoming.close();}
            }catch(IOException ex){break;}
        });}catch(RejectedExecutionException full){listener=null;server.close();throw new IOException(full);}
        if(useUdp){
            lan.start(server.getLocalPort(),io,localRoutes);
            queryIfNeeded();
            clock.schedule(this::queryIfNeeded,1,TimeUnit.SECONDS);
            clock.schedule(this::queryIfNeeded,3,TimeUnit.SECONDS);
        }
    }
    private void registerLan(){
        if(closed||registration!=null||listener==null)return;
        NsdServiceInfo info=new NsdServiceInfo();
        info.setServiceType(TYPE);info.setServiceName(lanId);info.setPort(listener.getLocalPort());
        info.setAttribute("proof",code.proof(lanId));
        NsdManager.RegistrationListener next=new NsdManager.RegistrationListener(){
            public void onServiceRegistered(NsdServiceInfo s){}
            public void onRegistrationFailed(NsdServiceInfo s,int e){post(()->{if(registration==this)registration=null;});}
            public void onServiceUnregistered(NsdServiceInfo s){post(()->{if(registration==this)registration=null;});}
            public void onUnregistrationFailed(NsdServiceInfo s,int e){}
        };
        registration=next;
        try{nsd.registerService(info,NsdManager.PROTOCOL_DNS_SD,next);}
        catch(RuntimeException failure){if(registration==next)registration=null;}
    }
    private void startDiscovery(){
        if(closed||discovery!=null)return;
        final long g=++generation;
        NsdManager.DiscoveryListener next=new NsdManager.DiscoveryListener(){
            public void onStartDiscoveryFailed(String s,int e){post(()->{if(discovery==this&&generation==g)restartDiscovery();});}
            public void onStopDiscoveryFailed(String s,int e){}
            public void onDiscoveryStarted(String s){}
            public void onDiscoveryStopped(String s){post(()->{if(discovery==this&&generation==g)restartDiscovery();});}
            public void onServiceLost(NsdServiceInfo s){post(()->{
                if(discovery!=this||generation!=g)return;
                String id=s.getServiceName();knownNsd.remove(id);pending.remove(id);resolveRetries.remove(id);
                Endpoint foundNow=found.get(id);if(foundNow!=null&&foundNow.nsd)found.remove(id,foundNow);
            });}
            public void onServiceFound(NsdServiceInfo s){post(()->{
                if(discovery!=this||generation!=g)return;
                String id=s.getServiceName();if(!id.matches("[a-f0-9]{32}")||lanId.equals(id)||
                    knownNsd.size()>=64&&!knownNsd.containsKey(id))return;
                knownNsd.put(id,s);
                if(!id.equals(resolving)){pending.put(id,s);resolve();}
            });}
        };
        discoveryStarted=System.nanoTime();discovery=next;
        try{nsd.discoverServices(TYPE,NsdManager.PROTOCOL_DNS_SD,next);}
        catch(RuntimeException failure){if(discovery==next)restartDiscovery();}
    }
    private void restartDiscovery(){
        generation++;resolveToken++;resolving=null;pending.clear();knownNsd.clear();resolveRetries.clear();
        NsdManager.DiscoveryListener old=discovery;discovery=null;
        if(old!=null)try{nsd.stopServiceDiscovery(old);}catch(RuntimeException ignored){}
        found.entrySet().removeIf(e->e.getValue().nsd);
    }
    private void resolve(){
        if(resolving!=null||closed||discovery==null||pending.isEmpty())return;
        Map.Entry<String,NsdServiceInfo> pick=pending.entrySet().iterator().next();
        String id=pick.getKey();NsdServiceInfo info=pick.getValue();pending.remove(id);resolving=id;
        long g=generation,v=++resolveToken;
        try{
            nsd.resolveService(info,new NsdManager.ResolveListener(){
                public void onResolveFailed(NsdServiceInfo s,int e){post(()->resolved(g,v,id,null));}
                public void onServiceResolved(NsdServiceInfo s){post(()->resolved(g,v,id,s));}
            });
        }catch(RuntimeException failure){resolved(g,v,id,null);return;}
        // Android can omit a resolver callback after a network transition.
        // Never let one missing callback permanently stall the whole queue.
        clock.schedule(()->resolved(g,v,id,null),3,TimeUnit.SECONDS);
    }
    private void resolved(long g,long token,String id,NsdServiceInfo s){
        if(closed||generation!=g||resolveToken!=token||!id.equals(resolving))return;
        resolving=null;resolveToken++;
        if(knownNsd.containsKey(id)){
            if(s!=null){
                resolveRetries.remove(id);
                InetAddress a=s.getHost();byte[] proof=s.getAttributes().get("proof");
                if(id.equals(s.getServiceName())&&a!=null&&s.getPort()>0&&proof!=null&&
                   java.security.MessageDigest.isEqual(proof,SpaceCode.utf(code.proof(id))))
                    recordEndpoint(id,new InetSocketAddress(a,s.getPort()),true);
            }else{
                int attempts=resolveRetries.getOrDefault(id,0);
                if(attempts<2){
                    resolveRetries.put(id,attempts+1);
                    clock.schedule(()->{
                        if(!closed&&g==generation&&knownNsd.containsKey(id)&&!id.equals(resolving)){
                            pending.put(id,knownNsd.get(id));resolve();
                        }
                    },500L*(attempts+1),TimeUnit.MILLISECONDS);
                }
            }
        }
        resolve();
    }
    private void direct(Socket socket,String key,String expectedSession,String expectedPeer,InetSocketAddress address,boolean strictLocal){
        Link link=null;
        try(Socket s=socket){
            if(closed)return;
            if(address!=null){
                SpaceLanRoutes.Route route=localRoute(address.getAddress());
                if(route!=null)route.net.bindSocket(s);
                else if(strictLocal)return; // A cached/broadcast address may never escape the connected LAN.
                s.connect(address,3500);
            }
            s.setTcpNoDelay(true);s.setSoTimeout(5000);
            DataInputStream input=new DataInputStream(s.getInputStream());
            DataOutputStream output=new DataOutputStream(s.getOutputStream());
            String local=SpaceCode.id();
            output.write(SpaceCode.utf(lanId+local));
            byte[] handshake=new byte[64];input.readFully(handshake);
            String both=new String(handshake,StandardCharsets.US_ASCII);
            if(!both.matches("[0-9a-f]{64}")||lanId.equals(both.substring(0,32))||
               expectedSession!=null&&!both.startsWith(expectedSession))return;
            link=new Link(local,both.substring(32),s,null,both.substring(0,32),expectedPeer,address);
            link.begin();
            while(!closed&&!link.dead){
                int n=input.readInt();
                if(n<29||n>MAX)break;
                byte[] packet=new byte[n];input.readFully(packet);
                link.receive(packet);
                s.setSoTimeout(32000);
            }
        }catch(Exception ignored){}
        finally{
            if(link!=null)link.stop();
            if(key!=null)attempting.remove(key);
            if(address!=null)attemptingAddresses.remove(address);
        }
    }
    private synchronized void connect(){
        if(closed)return;
        Relay r=new Relay();relay=r;
        Request req=new Request.Builder().url("wss://"+code.host+"/notes-space/v1")
            .header("Authorization","Bearer "+code.room).header("X-Device",r.id).build();
        r.ws=HTTP.newWebSocket(req,r);
    }
    boolean connected(){Relay r=relay;return r!=null&&r.open;}
    private final class Relay extends WebSocketListener{
        final String id=SpaceCode.id();
        final Map<String,Link> routes=new ConcurrentHashMap<>();
        volatile WebSocket ws;
        volatile boolean open;
        public void onOpen(WebSocket s,Response res){open=true;delay=1;hub.signal();NoteSync.changed(app);}
        public void onMessage(WebSocket s,String msg){
            if(closed||relay!=this)return;
            if(msg.equals("!")){NoteSync.changed(app);return;}
            if(!msg.matches("[+-][a-f0-9]{32}"))return;
            String other=msg.substring(1);
            if(msg.charAt(0)=='-'){
                Link gone=routes.remove(other);
                if(gone!=null)gone.stop();
            }else if(!routes.containsKey(other)&&routes.size()<16){
                Link link=new Link(id,other,null,this);routes.put(other,link);link.begin();
            }
        }
        public void onMessage(WebSocket s,ByteString msg){
            if(closed||relay!=this||msg.size()<=32||msg.size()>MAX+32)return;
            Link link=routes.get(msg.substring(0,32).utf8());
            if(link!=null)try{link.receive(msg.substring(32).toByteArray());}
            catch(Exception e){link.stop();}
        }
        public void onFailure(WebSocket s,Throwable e,Response r){lost();}
        public void onClosing(WebSocket s,int n,String msg){s.close(n,null);lost();}
        public void onClosed(WebSocket s,int n,String msg){lost();}
        void lost(){
            synchronized(SpaceWire.this){
                if(closed||relay!=this)return;
                relay=null;open=false;
                clock.schedule(SpaceWire.this::connect,delay,TimeUnit.SECONDS);
                delay=Math.min(60,delay*2);
            }
            for(Link link:routes.values())link.stop();
            hub.signal();
        }
    }
    final class Link {
        final String local,other,remoteLanId,expectedPeer;
        final Socket socket;
        final Relay via;
        final InetSocketAddress dialAddress;
        volatile String peer,version,name;
        volatile boolean dead,pinging;
        private long sent,received;
        Link(String from,String to,Socket s,Relay relay){this(from,to,s,relay,null,null,null);}
        Link(String from,String to,Socket s,Relay relay,String remote,String expected,InetSocketAddress address){
            local=from;other=to;socket=s;via=relay;remoteLanId=remote;expectedPeer=expected;dialAddress=address;
        }
        boolean direct(){return socket!=null;}
        private boolean preferred(){return remoteLanId!=null&&(lanId.compareTo(remoteLanId)<0)==(dialAddress!=null);}
        boolean acceptsPeer(String stable){
            if(expectedPeer!=null&&!expectedPeer.equals(stable))return false;
            if(!direct())return true;
            // Group proof already succeeded. Resolve crossing duplicate TCP
            // connections deterministically; never discard the sole live route.
            for(Link l:links)if(l!=this&&l.direct()&&l.active()&&stable.equals(l.peer)&&
                Objects.equals(remoteLanId,l.remoteLanId)&&(!preferred()||l.preferred()))return false;
            return true;
        }
        void confirmedPeer(String stable){
            if(!direct()||closed||!stable.equals(peer))return;
            if(dialAddress!=null)rememberEndpoint(this,dialAddress);
            Endpoint advertised=found.get(remoteLanId);
            if(advertised!=null&&advertised.expires>=System.nanoTime())rememberEndpoint(this,advertised.address);
            // A newer session of the same stable identity supersedes its
            // stale route. Same-session duplicates retire only the secondary.
            for(Link l:links)if(l!=this&&l.direct()&&l.active()&&stable.equals(l.peer)&&
                (!Objects.equals(remoteLanId,l.remoteLanId)||preferred()&&!l.preferred()))l.stop();
        }
        void begin(){
            links.add(this);
            if(closed){stop();return;}
            // Send no user information until the other side has authenticated.
            send(new byte[]{0});
        }
        void receive(byte[] packet)throws Exception{
            if(dead||closed)return;
            byte[] data=code.crypt(false,other,local,received++,packet);
            if(received==1){
                if(data.length!=1||data[0]!=0)throw new IOException();
                hub.hello(this);
            }else if(data[0]!=0)hub.message(this,data);
        }
        synchronized boolean send(byte[] data){
            if(dead||closed)return false;
            try{
                byte[] body=code.crypt(true,local,other,sent++,data);
                if(body.length>MAX)throw new IOException();
                if(socket!=null){
                    DataOutputStream out=new DataOutputStream(socket.getOutputStream());
                    out.writeInt(body.length);out.write(body);
                }else{
                    byte[] full=Arrays.copyOf(SpaceCode.utf(other),body.length+32);
                    System.arraycopy(body,0,full,32,body.length);
                    if(!via.ws.send(ByteString.of(full)))throw new IOException();
                }
                return true;
            }catch(Exception e){stop();return false;}
        }
        void stop(){
            dead=true;
            if(socket!=null)try{socket.close();}catch(IOException ignored){}
            if(links.remove(this)){
                hub.lost(this);
                if(via!=null&&via.routes.remove(other,this)&&!closed&&via==relay)via.ws.cancel();
            }
        }
        boolean active(){return !dead&&!closed;}
    }
    public synchronized void close(){
        closed=true;lan.close();
        NsdManager.RegistrationListener reg=registration;registration=null;
        NsdManager.DiscoveryListener browse=discovery;discovery=null;
        if(reg!=null)try{nsd.unregisterService(reg);}catch(RuntimeException ignored){}
        if(browse!=null)try{nsd.stopServiceDiscovery(browse);}catch(RuntimeException ignored){}
        if(listener!=null)try{listener.close();}catch(IOException ignored){}
        if(relay!=null&&relay.ws!=null)relay.ws.cancel();
        for(Link l:links)l.stop();
        clock.shutdownNow();io.shutdownNow();
    }
}
