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
    private final Map<String,InetSocketAddress> found=new ConcurrentHashMap<>();
    private final Set<String> attempting=ConcurrentHashMap.newKeySet();
    private final Set<Link> links=ConcurrentHashMap.newKeySet();
    private final Queue<NsdServiceInfo> pending=new ConcurrentLinkedQueue<>();
    private final Map<String,Integer> resolveRetries=new ConcurrentHashMap<>();
    private void retryResolve(NsdServiceInfo info){
        if(closed)return;
        String id=info.getServiceName();
        if(!resolveRetries.containsKey(id)&&resolveRetries.size()>=64)return;
        int attempt=resolveRetries.merge(id,1,Integer::sum);
        // Bounded retry for Android NSD's transient START/RESOLVE failures.
        if(attempt<=2)try{clock.schedule(()->{
            if(!closed&&resolveRetries.containsKey(id)&&pending.size()<64){pending.add(info);resolve();}
        },2L*attempt,TimeUnit.SECONDS);}catch(RejectedExecutionException ignored){}
    }
    private volatile ServerSocket listener;
    private volatile Relay relay;
    private volatile boolean closed,registered,browsing,resolving;
    private int delay=1;
    SpaceWire(Context c,SpaceHub h,SpaceCode k){
        hub=h;code=k;app=c.getApplicationContext();nsd=(NsdManager)c.getSystemService(Context.NSD_SERVICE);
    }
    void start(){
        clock.scheduleWithFixedDelay(()->{
            if(closed)return;
            try{
                if(listener==null)startLan();
                if(!registered&&listener!=null)registerLan();
                if(!browsing){nsd.discoverServices(TYPE,NsdManager.PROTOCOL_DNS_SD,discovery);browsing=true;}
                resolve();
                for(Map.Entry<String,InetSocketAddress> e:found.entrySet())
                    attemptLan(e.getKey(),e.getValue());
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
    // Dial as soon as authenticated DNS-SD resolves a peer; the clock is
    // only a fallback. Both paths use the same one-dial-per-peer gate.
    private void attemptLan(String id,InetSocketAddress address){
        if(closed||lanId.compareTo(id)>=0||!attempting.add(id))return;
        try{io.execute(()->direct(new Socket(),id,address));}
        catch(RejectedExecutionException ex){attempting.remove(id);}
    }
    private synchronized void startLan()throws IOException{
        if(closed)return;
        ServerSocket server=new ServerSocket(0,12);
        listener=server;
        io.execute(()->{
            while(!closed)try{
                Socket incoming=server.accept();
                try{io.execute(()->direct(incoming,null,null));}
                catch(RejectedExecutionException ex){incoming.close();}
            }catch(IOException ex){break;}
        });
    }
    private synchronized void registerLan(){
        if(closed)return;
        NsdServiceInfo info=new NsdServiceInfo();
        info.setServiceType(TYPE);info.setServiceName(lanId);info.setPort(listener.getLocalPort());
        info.setAttribute("proof",code.proof(lanId));
        nsd.registerService(info,NsdManager.PROTOCOL_DNS_SD,registration);
        registered=true;
    }
    private final NsdManager.RegistrationListener registration=new NsdManager.RegistrationListener(){
        public void onServiceRegistered(NsdServiceInfo s){}
        public void onRegistrationFailed(NsdServiceInfo s,int e){registered=false;}
        public void onServiceUnregistered(NsdServiceInfo s){}
        public void onUnregistrationFailed(NsdServiceInfo s,int e){}
    };
    private final NsdManager.DiscoveryListener discovery=new NsdManager.DiscoveryListener(){
        public void onStartDiscoveryFailed(String s,int e){browsing=false;}
        public void onStopDiscoveryFailed(String s,int e){}
        public void onDiscoveryStarted(String s){}
        public void onDiscoveryStopped(String s){browsing=false;}
        public void onServiceLost(NsdServiceInfo s){found.remove(s.getServiceName());resolveRetries.remove(s.getServiceName());}
        public void onServiceFound(NsdServiceInfo s){
            if(closed||!s.getServiceName().matches("[a-f0-9]{32}")||lanId.equals(s.getServiceName())||pending.size()>64)return;
            pending.add(s);resolve();
        }
    };
    private synchronized void resolve(){
        if(resolving||closed)return;
        NsdServiceInfo next=pending.poll();
        if(next==null)return;
        resolving=true;
        try{
            nsd.resolveService(next,new NsdManager.ResolveListener(){
                public void onResolveFailed(NsdServiceInfo s,int e){resolving=false;retryResolve(next);resolve();}
                public void onServiceResolved(NsdServiceInfo s){
                    try{
                        String id=s.getServiceName();resolveRetries.remove(id);
                        InetAddress a=s.getHost();
                        if(a!=null&&!a.isLoopbackAddress()&&!a.isMulticastAddress()&&!a.isAnyLocalAddress()&&s.getPort()>0&&
                            Arrays.equals(s.getAttributes().get("proof"),SpaceCode.utf(code.proof(id)))){
                            InetSocketAddress address=new InetSocketAddress(a,s.getPort());
                            found.put(id,address);
                            attemptLan(id,address);
                        }
                    }finally{resolving=false;resolve();}
                }
            });
        }catch(RuntimeException ex){resolving=false;retryResolve(next);}
    }
    private void direct(Socket socket,String expected,InetSocketAddress address){
        Link link=null;
        try(Socket s=socket){
            if(closed)return;
            if(address!=null)s.connect(address,3500);
            s.setTcpNoDelay(true);s.setSoTimeout(5000);
            DataInputStream input=new DataInputStream(s.getInputStream());
            DataOutputStream output=new DataOutputStream(s.getOutputStream());
            String local=SpaceCode.id();
            output.write(SpaceCode.utf(lanId+local));
            byte[] handshake=new byte[64];input.readFully(handshake);
            String both=new String(handshake,StandardCharsets.US_ASCII);
            if(!both.matches("[0-9a-f]{64}")||expected!=null&&!both.startsWith(expected))return;
            link=new Link(local,both.substring(32),s,null);
            link.begin();
            while(!closed&&!link.dead){
                int n=input.readInt();
                if(n<29||n>MAX)break;
                byte[] packet=new byte[n];input.readFully(packet);
                link.receive(packet);
                s.setSoTimeout(32000); // existing 15s authenticated heartbeat; expire after two missed intervals
            }
        }catch(Exception ignored){}
        finally{
            if(link!=null)link.stop();
            if(expected!=null)attempting.remove(expected);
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
        final String local,other;
        final Socket socket;
        final Relay via;
        volatile String peer,version,name;
        volatile boolean dead,pinging;
        private long sent,received;
        Link(String from,String to,Socket s,Relay relay){local=from;other=to;socket=s;via=relay;}
        boolean direct(){return socket!=null;}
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
        closed=true;
        clock.shutdownNow();io.shutdownNow();
        if(registered)try{nsd.unregisterService(registration);}catch(RuntimeException ignored){}
        if(browsing)try{nsd.stopServiceDiscovery(discovery);}catch(RuntimeException ignored){}
        if(listener!=null)try{listener.close();}catch(IOException ignored){}
        if(relay!=null&&relay.ws!=null)relay.ws.cancel();
        for(Link l:links)l.stop();
    }
}
