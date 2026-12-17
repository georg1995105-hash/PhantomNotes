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
            hub.scan();hub.scheduleCopies();
            if(active())main.postDelayed(this,90000);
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
    private boolean active(){return running==this&&!stopping&&hub.enabled();}
    private void checkNetwork(Network net){
        if(!active())return;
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
        if(!SpaceLocalRelease.lanAllowed(c.getSharedPreferences("space-v1",MODE_PRIVATE)))return;
        SpaceService s=running;
        if(s!=null&&!s.stopping){s.main.post(()->{if(s.active()&&s.publishNotice(false)){s.observe();s.hub.connect();}});return;}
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
        NotificationManager m=getSystemService(NotificationManager.class);
        m.createNotificationChannel(new NotificationChannel(CHANNEL,"Связь устройств",NotificationManager.IMPORTANCE_LOW));
        if(!publishNotice(false))return;
        running=this;
        try{getSystemService(ConnectivityManager.class).registerDefaultNetworkCallback(networks);}catch(RuntimeException ignored){}
    }
    private boolean publishNotice(boolean force){
        String ticket=hub.exchangeTicket();
        if(!force&&ticket.equals(publishedTicket))return true;
        PendingIntent open=PendingIntent.getActivity(this,41,new Intent(this,SpaceDevices.class),PendingIntent.FLAG_IMMUTABLE);
        Intent stop=new Intent(this,Disable.class).setAction(ACTION_DISABLE).putExtra("exchange-ticket",ticket);
        PendingIntent disable=PendingIntent.getBroadcast(this,42,stop,PendingIntent.FLAG_IMMUTABLE|PendingIntent.FLAG_CANCEL_CURRENT);
        Notification n=new Notification.Builder(this,CHANNEL)
            .setSmallIcon(getResources().getIdentifier("space_devices","drawable",getPackageName()))
            .setContentTitle("Пространство · обмен включён").setContentText("Разверните уведомление, чтобы отключить обмен")
            .setOnlyAlertOnce(true).setOngoing(true).setContentIntent(open)
            .addAction(new Notification.Action.Builder(getResources().getIdentifier("i_pause","drawable",getPackageName()),"Отключить обмен",disable).build())
            .build();
        try{startForeground(NOTICE,n);publishedTicket=ticket;hub.backgroundFailed=false;return true;}
        catch(RuntimeException e){hub.backgroundFailed=true;hub.signal();stopSelf();return false;}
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
            ensure(c);
        }
    }
}
