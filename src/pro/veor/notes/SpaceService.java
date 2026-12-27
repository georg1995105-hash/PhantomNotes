package pro.veor.notes;

import android.app.*;
import android.content.*;
import android.database.ContentObserver;
import android.net.*;
import android.os.*;
import android.provider.MediaStore;
import java.util.*;

public final class SpaceService extends Service {
    private static volatile SpaceService running;
    static final String CHANNEL="space-link";
    private static final int NOTICE=410;
    private static final String ACTION_DISABLE="pro.veor.notes.space.DISABLE_EXCHANGE";
    private SpaceHub hub;
    private String publishedTicket;
    private volatile boolean stopping;
    private final Handler main=new Handler(Looper.getMainLooper());
    private final Runnable rescan=()->{if(active())hub.scan();};
    private final Runnable periodic=new Runnable(){
        public void run(){
            if(!active())return;
            hub.scan();
            if(active())main.postDelayed(this,90000);
        }
    };
    private final ContentObserver observer=new ContentObserver(main){
        public void onChange(boolean self){
            main.removeCallbacks(rescan);main.postDelayed(rescan,1200);
        }
    };
    // A VPN can remain the default route across a Wi-Fi handover. Observe
    // local transports separately, without requesting a network or binding it.
    private final Set<Network> local=new HashSet<>();
    private Set<Network> connected=Collections.emptySet();
    private final Map<Network,String> addresses=new HashMap<>();
    private Map<Network,String> connectedAddresses=Collections.emptyMap();
    private Map<Network,String> routeAddresses(Set<Network> selected){
        Map<Network,String> snapshot=new HashMap<>();
        for(Network n:selected)snapshot.put(n,addresses.get(n));
        return snapshot;
    }
    private void addressChanged(Network n,LinkProperties p){
        if(!routes().contains(n))return;
        String next=String.valueOf(p.getInterfaceName())+p.getLinkAddresses().toString();
        String prior=addresses.put(n,next);
        if(prior!=null&&!prior.equals(next))changed();
        if(prior==null&&connected.contains(n))connectedAddresses.put(n,next);
    }
    private Network fallback;
    private Set<Network> routes(){
        if(!local.isEmpty())return new HashSet<>(local);
        return fallback==null?Collections.emptySet():Collections.singleton(fallback);
    }
    private final Runnable reconnect=()->{
        if(!active())return;
        Set<Network> next=routes();
        Map<Network,String> current=routeAddresses(next);
        if(next.equals(connected)&&current.equals(connectedAddresses))return;
        connected=next;connectedAddresses=current;
        hub.disconnect();
        if(active())hub.connect();
    };
    private void changed(){
        if(!active())return;
        main.removeCallbacks(reconnect);
        main.postDelayed(reconnect,200);
    }
    private final ConnectivityManager.NetworkCallback networks=new ConnectivityManager.NetworkCallback(){
        public void onAvailable(Network n){fallback=n;changed();}
        public void onLost(Network n){if(n.equals(fallback)){fallback=null;if(!local.contains(n))addresses.remove(n);changed();}}
        public void onLinkPropertiesChanged(Network n,LinkProperties p){addressChanged(n,p);}
    };
    private final ConnectivityManager.NetworkCallback lan=new ConnectivityManager.NetworkCallback(){
        public void onAvailable(Network n){if(local.add(n))changed();}
        public void onLost(Network n){if(local.remove(n)){if(!n.equals(fallback))addresses.remove(n);changed();}}
        public void onLinkPropertiesChanged(Network n,LinkProperties p){addressChanged(n,p);}
    };
    private boolean active(){return running==this&&!stopping&&hub.enabled()&&!hub.cloudOnly();}
    private void watchNetworks(){
        ConnectivityManager manager=getSystemService(ConnectivityManager.class);
        if(manager==null)return;
        // Deliver callbacks on main, after the initial snapshot, so the first
        // registration doesn't immediately tear down a newly authenticated link.
        try{
            manager.registerDefaultNetworkCallback(networks,main);
            fallback=manager.getActiveNetwork();
        }catch(RuntimeException ignored){}
        try{
            NetworkRequest request=new NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                .addTransportType(NetworkCapabilities.TRANSPORT_ETHERNET)
                .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN).build();
            manager.registerNetworkCallback(request,lan,main);
            for(Network n:manager.getAllNetworks()){
                NetworkCapabilities caps=manager.getNetworkCapabilities(n);
                if(caps!=null&&caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
                    &&caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_RESTRICTED)
                    &&caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_TRUSTED)
                    &&(caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)||caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)))local.add(n);
            }
        }catch(RuntimeException ignored){}
        connected=routes();
        for(Network n:connected)try{
            LinkProperties p=manager.getLinkProperties(n);
            if(p!=null)addresses.put(n,String.valueOf(p.getInterfaceName())+p.getLinkAddresses().toString());
        }catch(RuntimeException ignored){}
        connectedAddresses=routeAddresses(connected);
    }
    private List<Uri> watching;
    private void observe(){
        List<Uri> trees=hub.trees();
        if(trees.equals(watching))return;
        watching=trees;
        getContentResolver().unregisterContentObserver(observer);
        if(trees.isEmpty())return;
        List<Uri> all=new ArrayList<>(trees);
        all.add(MediaStore.Files.getContentUri("external"));
        for(Uri uri:all)if(!SpaceLibrary.isSource(uri)&&!SpaceAuto.isSource(uri))try{getContentResolver().registerContentObserver(uri,true,observer);}catch(RuntimeException ignored){}
    }
    static void stop(Context c){
        SpaceService s=running;
        if(s!=null){
            s.stopping=true;
            s.main.removeCallbacks(s.reconnect);
            s.main.removeCallbacks(s.periodic);
            s.main.removeCallbacks(s.rescan);
        }
        c.stopService(new Intent(c,SpaceService.class));
    }
    static void ensure(Context c){ensure(c,false);}
    static void resume(Context c){ensure(c,true);}
    private static void ensure(Context c,boolean foreground){
        if(!SpaceLocalRelease.lanAllowed(c.getSharedPreferences("space-v1",MODE_PRIVATE)))return;
        SpaceService s=running;
        if(s!=null&&!s.stopping){s.main.post(()->{if(s.active()&&s.publishNotice(false)){s.observe();if(foreground)s.hub.foregroundConnect();else s.hub.connect();}});return;}
        try{c.startForegroundService(new Intent(c,SpaceService.class));}
        catch(RuntimeException e){SpaceHub h=SpaceHub.get(c);h.backgroundFailed=true;h.signal();}
    }
    static void refreshNotice(){
        SpaceService service=running;
        if(service!=null)service.main.post(()->{if(service.active())service.publishNotice(true);});
    }
    public void onCreate(){
        super.onCreate();
        hub=SpaceHub.get(this);
        if(!hub.enabled()||hub.cloudOnly()){stopSelf();return;}
        NotificationManager m=getSystemService(NotificationManager.class);
        m.createNotificationChannel(new NotificationChannel(CHANNEL,"Связь устройств",NotificationManager.IMPORTANCE_LOW));
        if(!publishNotice(false))return;
        running=this;
        watchNetworks();
    }
    private boolean publishNotice(boolean force){
        String ticket=hub.exchangeTicket();
        if(!force&&ticket.equals(publishedTicket))return true;
        PendingIntent open=PendingIntent.getActivity(this,41,new Intent(this,SpaceDevices.class).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),PendingIntent.FLAG_IMMUTABLE);
        Intent stop=new Intent(this,Disable.class).setAction(ACTION_DISABLE).putExtra("exchange-ticket",ticket);
        PendingIntent disable=PendingIntent.getBroadcast(this,42,stop,PendingIntent.FLAG_IMMUTABLE|PendingIntent.FLAG_CANCEL_CURRENT);
        Notification.Builder notice=new Notification.Builder(this,CHANNEL)
            .setSmallIcon(getResources().getIdentifier("space_devices","drawable",getPackageName()))
            .setContentTitle("Обмен в фоне")
            .setOnlyAlertOnce(true).setOngoing(true).setContentIntent(open)
            .addAction(new Notification.Action.Builder(getResources().getIdentifier("i_stop_exchange","drawable",getPackageName()),"Отключить",disable).build());
        if(Build.VERSION.SDK_INT>=31)notice.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE);
        try{
            startForeground(NOTICE,notice.build());publishedTicket=ticket;
            if(hub.backgroundFailed){hub.backgroundFailed=false;hub.signal();}
            return true;
        }catch(RuntimeException e){hub.backgroundFailed=true;hub.signal();stopSelf();return false;}
    }
    public int onStartCommand(Intent intent,int flags,int id){
        if(running!=this||!hub.enabled()||hub.cloudOnly()){stopSelf();return START_NOT_STICKY;}
        stopping=false;
        if(!publishNotice(false))return START_NOT_STICKY;
        hub.connect();observe();main.removeCallbacks(periodic);main.post(periodic);
        return START_STICKY;
    }
    public void onDestroy(){
        if(running==this){
            running=null;hub.disconnect();
            try{getSystemService(ConnectivityManager.class).unregisterNetworkCallback(networks);}catch(RuntimeException ignored){}
            try{getSystemService(ConnectivityManager.class).unregisterNetworkCallback(lan);}catch(RuntimeException ignored){}
            getContentResolver().unregisterContentObserver(observer);
            main.removeCallbacksAndMessages(null);
        }
        stopForeground(STOP_FOREGROUND_REMOVE);
        super.onDestroy();
    }
    public IBinder onBind(Intent intent){return null;}
    public static final class Disable extends BroadcastReceiver {
        @Override public void onReceive(Context c,Intent intent){
            if(intent==null||!ACTION_DISABLE.equals(intent.getAction()))return;
            if(SpaceHub.get(c).disableExchange(intent.getStringExtra("exchange-ticket"))<0)
                android.widget.Toast.makeText(c,"Обмен остановлен. Не удалось сохранить настройку.",android.widget.Toast.LENGTH_LONG).show();
        }
    }
    public static final class Boot extends BroadcastReceiver {
        public void onReceive(Context c,Intent intent){
            SpaceLocalRelease.stopRetiredCloudJobs(c);
            NoteSync.resume(c);
            ensure(c);
        }
    }
}
