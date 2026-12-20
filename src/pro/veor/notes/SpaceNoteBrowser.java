package pro.veor.notes;

import android.app.*;
import android.content.Context;
import android.os.*;
import android.view.*;
import android.widget.*;
import java.io.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

/** A transient, read-only view of one authenticated peer. No exports, disk cache, WebView or note writes. */
final class SpaceNoteBrowser {
    private final Activity host;
    private final SpaceHub hub;
    private final String peer,ticket;
    private final int[] colors;
    private final Handler ui=new Handler(Looper.getMainLooper());
    private final ExecutorService worker=Executors.newSingleThreadExecutor();
    private final AtomicInteger generation=new AtomicInteger();
    private final ArrayDeque<Long> prior=new ArrayDeque<>();
    private AlertDialog dialog;
    private LinearLayout items;private ScrollView viewport;
    private long note,revision,offset,listCursor;
    private byte[] painted;
    private boolean closed;
    private final Runnable refresh=()->load(false);
    SpaceNoteBrowser(Activity host,SpaceHub hub,String peer){
        this.host=host;this.hub=hub;this.peer=peer;ticket=hub.exchangeTicket();colors=MainActivity.spacePalette(host);
    }
    private int dp(int n){return Math.round(host.getResources().getDisplayMetrics().density*n);}
    private boolean available(){
        return !closed&&!host.isFinishing()&&!host.isDestroyed()&&ticket.equals(hub.exchangeTicket())&&hub.peerNotes(peer)
            &&!host.getSharedPreferences("settings",Context.MODE_PRIVATE).getBoolean("app_lock",false);
    }
    void show(){
        if(!available()){close();return;}
        viewport=new ScrollView(host);items=new LinearLayout(host);items.setOrientation(LinearLayout.VERTICAL);
        items.setPadding(dp(18),0,dp(18),dp(8));viewport.addView(items);
        dialog=new AlertDialog.Builder(host).setTitle("Заметки устройства").setView(viewport)
            .setNegativeButton("Закрыть",null).create();
        dialog.setOnDismissListener(d->close());
        dialog.setOnKeyListener((d,key,event)->{
            if(key==KeyEvent.KEYCODE_BACK&&note!=0){
                if(event.getAction()==KeyEvent.ACTION_UP)list();return true;
            }
            return false;
        });
        dialog.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        dialog.show();load(true);
    }
    void connectionChanged(){if(!available())close();}
    void close(){
        if(closed)return;closed=true;generation.incrementAndGet();ui.removeCallbacks(refresh);worker.shutdownNow();
        painted=null;prior.clear();if(items!=null)items.removeAllViews();
        if(dialog!=null&&dialog.isShowing())dialog.dismiss();
    }
    private void label(String value,int size){
        TextView text=new TextView(host);text.setTextColor(colors[3]);text.setTextSize(size);text.setText(value);
        text.setPadding(0,dp(8),0,dp(8));items.addView(text);
    }
    private void action(String value,Runnable run){
        Button b=new Button(host);b.setText(value);b.setAllCaps(false);b.setMaxLines(2);b.setEllipsize(android.text.TextUtils.TruncateAt.END);b.setGravity(Gravity.START|Gravity.CENTER_VERTICAL);
        b.setMinHeight(dp(48));b.setOnClickListener(v->run.run());items.addView(b,-1,-2);
    }
    private void list(){note=revision=offset=0;load(true);}
    private void load(boolean moved){
        if(!available()){close();return;}
        ui.removeCallbacks(refresh);final int epoch=generation.incrementAndGet();
        final long id=note,at=id==0?listCursor:offset,ver=revision;
        if(moved){painted=null;items.removeAllViews();label("Загрузка…",16);viewport.scrollTo(0,0);}
        worker.execute(()->{
            byte[] data=null;
            try{if(generation.get()==epoch)data=hub.readPeerNotes(peer,id,at,ver);}catch(IOException ignored){}
            final byte[] result=data;
            ui.post(()->{
                if(generation.get()!=epoch||closed)return;
                if(!available()){close();return;}
                if(result==null){error();return;}
                if(!Arrays.equals(painted,result)){
                    try{items.removeAllViews();paint(result,id,at);painted=result;}
                    catch(IOException bad){error();return;}
                }
                ui.postDelayed(refresh,5000);
            });
        });
    }
    private void error(){
        painted=null;items.removeAllViews();label("Не удалось прочитать заметки. Возможно, запись изменилась или устройство отключилось.",16);
        action("Обновить список",()->{prior.clear();listCursor=0;list();});
    }
    private void paint(byte[] page,long id,long at)throws IOException{
        DataInputStream in=new DataInputStream(new ByteArrayInputStream(page));
        if(id==0){
            int count=in.readUnsignedByte();boolean more=in.readBoolean();
            if(count>SpaceNoteData.ROWS||more&&count==0)throw new IOException();
            long last=0;
            for(int i=0;i<count;i++){
                long row=in.readLong(),version=in.readLong();String title=in.readUTF().trim();
                if(row<=0||version<0||(i>0&&row>=last)||(at>0&&row>=at))throw new IOException();
                last=row;action(title.isEmpty()?"Без названия":title,()->{note=row;revision=version;offset=0;load(true);});
            }
            if(count==0)label("Нет доступных текстовых заметок",16);
            final long next=last;
            if(more)action("Ещё заметки",()->{prior.push(listCursor);listCursor=next;load(true);});
            if(!prior.isEmpty())action("Предыдущие заметки",()->{listCursor=prior.pop();load(true);});
        }else{
            boolean more=in.readBoolean();String title=in.readUTF(),text=in.readUTF();
            if(!title.isEmpty())label(title,20);
            if(!text.isEmpty())label(text,17);
            if(more)action("Дальше",()->{offset=at+SpaceNoteData.CHARS;load(true);});
            if(at>0)action("Предыдущая страница",()->{offset=Math.max(0,at-SpaceNoteData.CHARS);load(true);});
            action("К списку заметок",this::list);
        }
        if(in.available()!=0)throw new IOException();
    }
}
