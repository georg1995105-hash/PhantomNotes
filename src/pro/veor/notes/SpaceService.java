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
    private static final String CHANNEL="space-link";
    private SpaceHub hub;
    private volatile boolean stopping;
    private final Handler main=new Handler(Looper.getMainLooper());
    private final Runnable rescan=()->hub.scan();
    private final Runnable periodic=new Runnable(){
        public void run(){
            hub.scan();hub.scheduleCopies();
            main.postDelayed(this,90000);
        }
    };
    private final ContentObserver observer=new ContentObserver(main){
        public void onChange(boolean self){
            main.removeCallbacks(rescan);main.postDelayed(rescan,1200);
        }
    };
    private final ConnectivityManager.NetworkCallback networks=new ConnectivityManager.NetworkCallback(){
        public void onAvailable(Network n){main.post(()->checkNetwork(n));}
    };
    private Network last;
    private void checkNetwork(Network net){
        if(running!=this)return;
        if(last!=null&&!last.equals(net)){hub.disconnect();hub.connect();}
        last=net;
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
        if(s!=null)s.stopping=true;
        c.stopService(new Intent(c,SpaceService.class));
    }
    static void ensure(Context c){
        if(c.getSharedPreferences("space-v1",MODE_PRIVATE).getBoolean("cloud-only",false))return;
        SpaceService s=running;
        if(s!=null&&!s.stopping){s.main.post(()->{if(running==s){s.observe();s.hub.connect();}});return;}
        try{c.startForegroundService(new Intent(c,SpaceService.class));}
        catch(RuntimeException e){SpaceHub h=SpaceHub.get(c);h.backgroundFailed=true;h.signal();}
    }
    public void onCreate(){
        super.onCreate();
        hub=SpaceHub.get(this);
        NotificationManager m=getSystemService(NotificationManager.class);
        m.createNotificationChannel(new NotificationChannel(CHANNEL,"Связь устройств",NotificationManager.IMPORTANCE_LOW));
        PendingIntent open=PendingIntent.getActivity(this,41,new Intent(this,SpaceDevices.class),PendingIntent.FLAG_IMMUTABLE);
        Notification n=new Notification.Builder(this,CHANNEL)
            .setSmallIcon(getResources().getIdentifier("space_devices","drawable",getPackageName()))
            .setContentTitle("Пространство").setContentText("Связь устройств включена · Управление доступом")
            .setOnlyAlertOnce(true).setOngoing(true).setContentIntent(open).build();
        try{startForeground(410,n);}
        catch(RuntimeException e){hub.backgroundFailed=true;hub.signal();stopSelf();return;}
        running=this;hub.backgroundFailed=false;
        try{getSystemService(ConnectivityManager.class).registerDefaultNetworkCallback(networks);}catch(RuntimeException ignored){}
    }
    public int onStartCommand(Intent intent,int flags,int id){
        if(running!=this||!hub.enabled()||hub.cloudOnly()){stopSelf();return START_NOT_STICKY;}
        stopping=false;hub.connect();observe();main.removeCallbacks(periodic);main.post(periodic);
        return START_STICKY;
    }
    public void onDestroy(){
        if(running==this){
            running=null;hub.disconnect();
            try{getSystemService(ConnectivityManager.class).unregisterNetworkCallback(networks);}catch(RuntimeException ignored){}
            getContentResolver().unregisterContentObserver(observer);
            main.removeCallbacksAndMessages(null);
        }
        super.onDestroy();
    }
    public IBinder onBind(Intent intent){return null;}
    public static final class Boot extends BroadcastReceiver {
        public void onReceive(Context c,Intent intent){
            SharedPreferences p=c.getSharedPreferences("space-v1",MODE_PRIVATE);
            if(!p.getString("code","").isEmpty()&&p.getBoolean("on",true))ensure(c);
        }
    }
}
