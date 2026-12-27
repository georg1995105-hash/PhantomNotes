package pro.veor.notes;

import android.app.*;
import android.content.*;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.graphics.*;
import android.graphics.drawable.*;
import android.os.*;
import android.text.*;
import android.view.*;
import android.widget.*;
import java.util.*;

public final class SpaceDevices extends EmeraldActivity {
    private SpaceHub hub;
    private int[] c;
    private LinearLayout body;
    private String previous="";
    private SpaceNoteBrowser notebook;
    private static final int NOTIFICATION_PERMISSION=8330;
    private boolean noticed,wasVisible;
    static void copies(Activity a){show(a,null);}
    private final Runnable changed=this::render;
    static final int TABLET_ROUTE=8279;
    static void show(Activity a,int[] colors){
        Intent intent=new Intent(a,SpaceDevices.class);
        if(Emerald.kind(a)==1&&(a instanceof MainActivity||a instanceof SpaceActivity))
            a.startActivityForResult(intent.putExtra("emerald.workspace",true),TABLET_ROUTE);
        else a.startActivity(intent);
    }
    private void tabletRoute(int destination){
        if(destination==3)return;
        setResult(RESULT_OK,new Intent().putExtra("emerald.route",destination));
        finish();
    }
    private int dp(int x){return Math.round(getResources().getDisplayMetrics().density*x);}
    private void toast(String msg){Toast.makeText(this,msg,Toast.LENGTH_LONG).show();}
    public void onCreate(Bundle b){
        MainActivity.spaceTheme(this);super.onCreate(b);
        if(getSharedPreferences("settings",MODE_PRIVATE).getBoolean("app_lock",false)){finish();return;}
        c=MainActivity.spacePalette(this);hub=SpaceHub.get(this);
        getWindow().setStatusBarColor(c[0]);getWindow().setNavigationBarColor(c[0]);
        if(Color.luminance(c[0])>.5)getWindow().getDecorView().setSystemUiVisibility(8208);
        ScrollView scroll=new ScrollView(this);scroll.setBackground(Emerald.base(this,c));
        body=new LinearLayout(this);body.setOrientation(LinearLayout.VERTICAL);
        int margin=Math.max(dp(18),(getResources().getDisplayMetrics().widthPixels-dp(660))/2);
        body.setPadding(margin,dp(16),margin,dp(40));
        scroll.addView(body);
        if(Emerald.kind(this)==1&&getIntent().getBooleanExtra("emerald.workspace",false))
            setContentView(Emerald.shell(this,scroll,3,c,this::tabletRoute));
        else setContentView(scroll);
    }
    public void onResume(){
        super.onResume();
        if(hub!=null){updateNoticePermission();render();}
    }
    public void onStart(){
        super.onStart();if(hub==null)return;
        hub.listen(changed);NoteSync.addListener(changed);hub.refresh();render();
    }
    public void onStop(){
        if(notebook!=null)notebook.close();
        if(hub!=null)hub.unlisten(changed);
        NoteSync.removeListener(changed);
        super.onStop();
    }
    private TextView text(String label,int size,int color){
        TextView v=new TextView(this);v.setText(label);v.setTextSize(size);v.setTextColor(color);
        v.setPadding(dp(6),dp(10),dp(6),dp(8));v.setGravity(Gravity.CENTER_VERTICAL);return v;
    }
    private Drawable tile(int color,int border){
        GradientDrawable d=new GradientDrawable();d.setColor(color);d.setCornerRadius(dp(16));
        if(border!=0)d.setStroke(dp(2),border);return d;
    }
    private void interactive(View v,int color,String tag,Runnable action){
        v.setTag(tag);v.setFocusable(true);v.setOnClickListener(clicked->action.run());
        StateListDrawable bg=new StateListDrawable();
        bg.addState(new int[]{android.R.attr.state_focused},tile(color,c[2]));
        bg.addState(new int[]{android.R.attr.state_pressed},tile(c[6],0));
        bg.addState(new int[]{},tile(color,0));v.setBackground(bg);
    }
    private void button(String value,Runnable action){
        TextView t=text(value,16,c[2]);t.setMinHeight(dp(52));t.setPadding(dp(16),dp(10),dp(16),dp(10));
        interactive(t,c[1],value,action);card(t);
    }
    private void card(View row){
        LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-1,-2);
        lp.bottomMargin=dp(8);body.addView(row,lp);
    }
    private ImageButton icon(String name,String description,Runnable click){
        ImageButton b=new ImageButton(this);
        b.setImageResource(getResources().getIdentifier(name,"drawable",getPackageName()));
        b.setImageTintList(ColorStateList.valueOf(c[3]));b.setContentDescription(description);
        interactive(b,c[0],description,click);return b;
    }
    private void render(){
        Map<String,String> devices=hub.linkedDevices();
        boolean paired=!hub.code().isEmpty(),on=hub.enabled(),allowed=SpaceAuto.allowed(this);
        boolean notice=notificationsVisible(),failed=on&&hub.backgroundFailed,checking=hub.checking();
        // Don't rebuild the controls (or move D-pad focus) on a file-list refresh.
        StringBuilder state=new StringBuilder().append(paired).append(on).append(allowed).append(notice).append(failed).append(checking);
        Map<String,Boolean> peers=new LinkedHashMap<>();
        for(Map.Entry<String,String> e:devices.entrySet())if(!hub.self().equals(e.getKey())){
            boolean online=on&&hub.online(e.getKey());
            peers.put(e.getKey(),online);
            state.append(hub.peerNotes(e.getKey())).append(e.getKey()).append(':').append(e.getValue()).append(':').append(online);
        }
        state.append(hub.notesShared()).append(NoteSync.available(this)).append(NoteSync.status(this));
        if(notebook!=null)notebook.connectionChanged();
        if(previous.contentEquals(state))return;
        previous=state.toString();
        View focused=body.findFocus();
        Object focus=focused==null?null:focused.getTag();
        body.removeAllViews();
        LinearLayout header=new LinearLayout(this);header.setGravity(Gravity.CENTER_VERTICAL);
        ImageButton back=icon("i_back","Назад",this::finish);
        header.addView(back,dp(48),dp(48));
        TextView heading=text("Мои устройства",22,c[3]);heading.setTypeface(Typeface.DEFAULT_BOLD);
        header.addView(heading,new LinearLayout.LayoutParams(0,-2,1));
        header.addView(icon("i_more","Настройки доступа",this::accessControls),dp(48),dp(48));
        card(header);
        if(!peers.isEmpty()){
            TextView label=text("Подключённые устройства",15,c[4]);
            label.setPadding(dp(4),0,dp(4),dp(8));body.addView(label);
            for(Map.Entry<String,Boolean> peer:peers.entrySet())peerCard(peer.getKey(),devices.get(peer.getKey()),peer.getValue());
        }
        if(paired){
            toggle("Обмен в фоне",on,enabled->{
                if(enabled && NotesRecoveryGuard.blocksNetwork(this)){
                    NotesExchangeResume.ask(this,true,()->{previous="";render();});
                }else if(!hub.exchange(enabled)){
                    toast(enabled?"Не удалось сохранить настройку обмена. Привязка сохранена.":"Обмен отключён. Не удалось сохранить настройку.");
                }
                previous="";render();
            });
            if(!on && NotesRecoveryGuard.blocksNetwork(this))card(text("Обмен на паузе. Включите его переключателем выше.",13,c[4]));
            if(failed)button("Не удалось запустить · Повторить",hub::refresh);
            if(on&&!notice)button("Разрешить уведомление",this::allowNotification);
        }
        boolean television=SpaceAccess.tv(this);
        pairingControls(paired,television);
        if(paired&&on)noteToggle();
  if(paired&&on&&NotesLanInvite.current(this)!=null)card(text(NoteSync.status(this),13,c[4]));
        if(NoteSync.available(this))syncToggle();
        if(!allowed)button("Разрешить доступ к файлам",()->SpaceAccess.request(this));
        if(focus!=null||television){
            View target=body.findViewWithTag(focus==null?(paired?"Обмен в фоне":"Добавить устройство"):focus);
            if(target==null||!target.requestFocus())back.requestFocus();
        }
    }
    private void peerCard(String id,String name,boolean online){
        LinearLayout peer=new LinearLayout(this);peer.setGravity(Gravity.CENTER_VERTICAL);
        peer.setBackground(tile(c[1],0));peer.setPadding(dp(14),dp(12),dp(14),dp(12));
        peer.setMinimumHeight(dp(60));
        boolean light=Color.luminance(c[1])>.5;
        boolean checking=!online&&hub.checking();
        int color=online?(light?0xff126840:0xff9be3bc):checking?c[4]:(light?0xffa23232:0xfff28a8a);
        GradientDrawable dot=new GradientDrawable();dot.setShape(GradientDrawable.OVAL);dot.setColor(color);
        View marker=new View(this);marker.setBackground(dot);peer.addView(marker,dp(9),dp(9));
        LinearLayout labels=new LinearLayout(this);labels.setOrientation(LinearLayout.VERTICAL);
        labels.setPadding(dp(12),0,0,0);
        if(name==null||name.isEmpty())name="Имя пока не получено";
        TextView model=text(name,17,c[3]);model.setPadding(0,0,0,0);model.setMaxLines(2);model.setEllipsize(TextUtils.TruncateAt.END);
        TextView onlineText=text(online?"В сети":checking?"Проверка связи":"Не в сети",14,color);onlineText.setPadding(0,dp(2),0,0);
        labels.addView(model);labels.addView(onlineText);
        peer.addView(labels,new LinearLayout.LayoutParams(0,-2,1));
        // The source device explicitly grants ordinary text reads. This is
        // independent of local sharing, and never starts a note copy/sync.
        if(online&&hub.peerNotes(id)){
            TextView open=text("Открыть заметки",15,c[2]);open.setSingleLine(true);peer.addView(open);
            peer.setContentDescription("Заметки устройства · "+name+" · В сети");
            interactive(peer,c[1],"peer-notes:"+id,()->{
                if(!hub.online(id)||!hub.peerNotes(id)){previous="";render();return;}
                if(notebook!=null)notebook.close();
                notebook=new SpaceNoteBrowser(this,hub,id);notebook.show();
            });
        }
        card(peer);
    }
    private void noteToggle(){
        boolean allowed=hub.notesShared();int group=hub.session();
        toggle("Показывать мои заметки",allowed,on->{
            if(!on){hub.shareNotes(false,group);previous="";render();return;}
            // The switch reflects committed consent, not opening the dialog.
            previous="";render();
            new AlertDialog.Builder(this).setTitle("Открыть заметки своей группе?")
                .setMessage("Все устройства этой группы смогут читать текст ваших обычных заметок, пока вы в сети. Защищённые заметки и вложения не передаются.")
                .setNegativeButton("Отмена",null).setPositiveButton("Разрешить",(d,w)->{
                    if(!hub.shareNotes(true,group))toast("Не удалось разрешить доступ.");
                    previous="";render();
                }).show();
        });
    }
    private void syncToggle(){
        boolean enabled=NoteSync.enabled(this);
        String group=hub.code();
        toggle("Синхронизация заметок",enabled,on->{
            if(!on){
                if(!NoteSync.enable(this,false,group))toast("Не удалось сохранить настройку.");
                previous="";render();return;
            }
            previous="";render();
            new AlertDialog.Builder(this).setTitle("Синхронизировать заметки?")
                .setMessage("Доверенные устройства этой группы смогут редактировать и удалять заметки, ссылки и вложения. Передаются и защищённые заметки. На новом устройстве их открывает системный код, после чего можно задать отдельный PIN. PIN-коды не передаются.")
                .setNegativeButton("Отмена",null).setPositiveButton("Включить",(d,w)->{
                    if(!NoteSync.enable(this,true,group))toast("Не удалось включить синхронизацию.");
                    previous="";render();
                }).show();
        });
        if(enabled)card(text(NoteSync.status(this),13,c[4]));
    }
    private void pairingControls(boolean paired,boolean television){
        if(hub.cloudOnly())return;
        boolean enabled=!paired||hub.enabled();
        LinearLayout row=new LinearLayout(this);row.setBaselineAligned(false);row.setMinimumHeight(dp(90));
        qr(row,"Добавить устройство","i_qr_show",true,enabled,()->{
            if(hub.code().isEmpty()){
                if(television){SpacePair.show(this);return;}
                hub.change(SpaceCode.fresh());
            }
            if(hub.enabled())SpacePair.invite(this);
            else toast("Сначала включите обмен в фоне.");
        });
        if(!television&&getPackageManager().hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY)){
            row.addView(new View(this),dp(8),1);
            qr(row,"Сканировать QR","i_qr_scan",false,enabled,()->{
                if(hub.code().isEmpty()||hub.enabled())SpacePair.scan(this);
            });
        }
        card(row);
    }
    private void qr(LinearLayout row,String label,String icon,boolean show,boolean enabled,Runnable action){
        boolean light=Color.luminance(c[0])>.5;
        int background=show?(light?0xffe0f3ea:0xff203b32):(light?0xffe5edfc:0xff253548);
        int color=show?(light?0xff135c41:0xffb5e7cc):(light?0xff244d81:0xffc7dcff);
        TextView t=text(label,15,color);t.setGravity(Gravity.CENTER);t.setMinHeight(dp(90));
        t.setPadding(dp(6),dp(14),dp(6),dp(14));t.setCompoundDrawablePadding(dp(8));
        t.setCompoundDrawablesWithIntrinsicBounds(0,getResources().getIdentifier(icon,"drawable",getPackageName()),0,0);
        t.setCompoundDrawableTintList(ColorStateList.valueOf(color));
        interactive(t,background,label,action);t.setEnabled(enabled);t.setFocusable(enabled);
        if(!enabled)t.setAlpha(.55f);
        row.addView(t,new LinearLayout.LayoutParams(0,LinearLayout.LayoutParams.WRAP_CONTENT,1));
    }
    private void accessControls(){
        List<String> labels=new ArrayList<>();
        List<Runnable> actions=new ArrayList<>();
        labels.add("Переименовать");actions.add(this::rename);
        if(SpaceAuto.allowed(this)){
            labels.add("Исключения");actions.add(()->SpaceAccess.exclusions(this));
            if(hub.enabled()&&hub.automatic()&&Build.VERSION.SDK_INT>=30){
                boolean writable=hub.autoWritable();
                labels.add(writable?"Запретить удаление с других устройств":"Разрешить удаление с других устройств");
                String ticket=hub.exchangeTicket();
                actions.add(()->{
                    if(writable){hub.autoWrite(false);return;}
                    new AlertDialog.Builder(this).setTitle("Разрешить удаление?")
                        .setMessage("Связанные устройства смогут удалять оригиналы файлов.")
                        .setNegativeButton("Отмена",null).setPositiveButton("Разрешить",(d,w)->{
                            if(hub.enabled()&&hub.automatic()&&ticket.equals(hub.exchangeTicket())&&SpaceAuto.allowed(this))hub.autoWrite(true);
                        }).show();
                });
            }
        }
        boolean bin=hub.binEnabled();
        if(bin&&hub.hasTrash()){labels.add("Открыть корзину");actions.add(()->SpaceRemoval.trash(this));}
        labels.add(bin?"Отключить корзину":"Включить корзину");
        actions.add(()->{
            if(!bin){hub.bin(true);return;}
            new AlertDialog.Builder(this).setTitle("Отключить корзину?")
                .setMessage("После подтверждения оригинал удаляется без корзины.")
                .setNegativeButton("Отмена",null).setPositiveButton("Отключить",(d,w)->hub.bin(false)).show();
        });
        if(!hub.code().isEmpty()){
            int session=hub.session();
            labels.add("Удалить связь с устройствами");
            actions.add(()->new AlertDialog.Builder(this).setTitle("Удалить связь с устройствами?")
                .setMessage("Обмен остановится. Зашифрованные копии этой группы на этом устройстве будут удалены. Оригиналы на других устройствах не изменятся.")
                .setNegativeButton("Отмена",null).setPositiveButton("Удалить связь",(d,w)->{
                    if(session==hub.session()){SpacePair.disconnect(hub);render();}
                }).show());
        }
        new AlertDialog.Builder(this).setTitle(hub.name()).setItems(labels.toArray(new String[0]),(d,i)->actions.get(i).run()).show();
    }
    private void updateNoticePermission(){
        boolean visible=notificationsVisible();
        if(noticed&&!wasVisible&&visible&&hub.enabled())SpaceService.refreshNotice();
        noticed=true;wasVisible=visible;
    }
    private boolean notificationsVisible(){
        NotificationManager manager=getSystemService(NotificationManager.class);
        if(manager==null||!manager.areNotificationsEnabled())return false;
        NotificationChannel channel=manager.getNotificationChannel(SpaceService.CHANNEL);
        return channel==null||channel.getImportance()!=NotificationManager.IMPORTANCE_NONE;
    }
    private void allowNotification(){
        if(!hub.enabled()||notificationsVisible())return;
        String permission=android.Manifest.permission.POST_NOTIFICATIONS;
        SharedPreferences state=getSharedPreferences("settings",MODE_PRIVATE);
        if(Build.VERSION.SDK_INT>=33&&checkSelfPermission(permission)!=PackageManager.PERMISSION_GRANTED
            &&(!state.getBoolean("space-notice-requested",false)||shouldShowRequestPermissionRationale(permission))){
            state.edit().putBoolean("space-notice-requested",true).apply();
            requestPermissions(new String[]{permission},NOTIFICATION_PERMISSION);
            return;
        }
        try{
            startActivity(new Intent(android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                .putExtra(android.provider.Settings.EXTRA_APP_PACKAGE,getPackageName()));
        }catch(RuntimeException missing){toast("Включите уведомления в настройках Android для «Заметок».");}
    }
    private Switch toggle(String name,boolean checked,java.util.function.Consumer<Boolean> action){
        android.widget.Switch item=new android.widget.Switch(this);
        item.setTag(name);item.setContentDescription(name);item.setChecked(checked);item.setText(name);item.setTextSize(16);item.setTextColor(c[3]);
        item.setMinHeight(dp(56));item.setPadding(dp(16),dp(7),dp(14),dp(7));item.setSwitchPadding(dp(14));
        StateListDrawable bg=new StateListDrawable();
        bg.addState(new int[]{android.R.attr.state_focused},tile(c[6],c[2]));
        bg.addState(new int[]{android.R.attr.state_pressed},tile(c[6],0));
        bg.addState(new int[]{},tile(c[1],0));item.setBackground(bg);
        card(item);item.setOnCheckedChangeListener((v,on)->action.accept(on));return item;
    }
    private void rename(){
        EditText e=new EditText(this);e.setSingleLine();e.setTextColor(c[3]);e.setTextSize(17);
        e.setText(hub.name());e.selectAll();e.setFilters(new InputFilter[]{new InputFilter.LengthFilter(48)});
        FrameLayout wrap=new FrameLayout(this);wrap.setPadding(dp(22),dp(12),dp(22),0);wrap.addView(e);
        new AlertDialog.Builder(this).setTitle("Имя устройства").setView(wrap)
            .setNegativeButton("Отмена",null).setPositiveButton("Готово",(d,w)->{
                String value=e.getText().toString().trim();if(!value.isEmpty()){hub.rename(value);render();}
            }).show();
    }
    @Override protected void onActivityResult(int request,int result,Intent data){
        super.onActivityResult(request,result,data);
        SpaceRemoval.result(this,request,result);
    }
    @Override public void onRequestPermissionsResult(int code,String[] permissions,int[] results){
        super.onRequestPermissionsResult(code,permissions,results);
        if((code==NOTIFICATION_PERMISSION||SpaceAccess.permissionResult(this,code))&&hub!=null){
            if(code==NOTIFICATION_PERMISSION)updateNoticePermission();
            previous="";render();
        }
    }
}
