package pro.veor.notes;

import android.app.*;
import android.content.*;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.graphics.*;
import android.graphics.drawable.*;
import android.net.Uri;
import android.os.*;
import android.text.*;
import android.view.*;
import android.widget.*;
import java.util.*;

public final class SpaceDevices extends Activity {
    private SpaceHub hub;
    private int[] c;
    private LinearLayout body;
    private String previous="";
    private TextView status,storage;
    private boolean reading;
    private final Runnable changed=this::render;
    static void show(Activity a,int[] colors){a.startActivity(new Intent(a,SpaceDevices.class));}
    private int dp(int x){return Math.round(getResources().getDisplayMetrics().density*x);}
    private void toast(String msg){Toast.makeText(this,msg,Toast.LENGTH_LONG).show();}
    public void onCreate(Bundle b){
        MainActivity.spaceTheme(this);super.onCreate(b);
        if(getSharedPreferences("settings",MODE_PRIVATE).getBoolean("app_lock",false)){finish();return;}
        c=MainActivity.spacePalette(this);hub=SpaceHub.get(this);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        getWindow().setStatusBarColor(c[0]);getWindow().setNavigationBarColor(c[0]);
        if(Color.luminance(c[0])>.5)getWindow().getDecorView().setSystemUiVisibility(8208);
        ScrollView scroll=new ScrollView(this);scroll.setBackgroundColor(c[0]);
        body=new LinearLayout(this);body.setOrientation(LinearLayout.VERTICAL);
        int margin=Math.max(dp(18),(getResources().getDisplayMetrics().widthPixels-dp(660))/2);
        body.setPadding(margin,dp(16),margin,dp(40));
        scroll.addView(body);setContentView(scroll);
    }
    public void onResume(){
        super.onResume();
        if(hub!=null){
            SpaceAccess.resume(this);
            previous="";render();
        }
    }
    public void onStart(){
        super.onStart();if(hub==null)return;
        hub.listen(changed);hub.refresh();render();
    }
    public void onStop(){if(hub!=null)hub.unlisten(changed);super.onStop();}
    private TextView text(String label,int size,int color){
        TextView v=new TextView(this);v.setText(label);v.setTextSize(size);v.setTextColor(color);
        v.setPadding(dp(6),dp(10),dp(6),dp(8));v.setGravity(Gravity.CENTER_VERTICAL);return v;
    }
    private void title(String value){
        TextView t=text(value,19,c[3]);t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setPadding(dp(5),dp(23),dp(4),dp(9));body.addView(t);
    }
    private Drawable tile(int color,int border){
        GradientDrawable d=new GradientDrawable();d.setColor(color);d.setCornerRadius(dp(16));
        if(border!=0)d.setStroke(dp(2),border);return d;
    }
    private void button(String value,Runnable action){
        TextView t=text(value,16,c[2]);t.setTag(value);t.setFocusable(true);t.setMinHeight(dp(54));
        t.setPadding(dp(16),dp(12),dp(16),dp(12));t.setOnClickListener(v->action.run());
        StateListDrawable bg=new StateListDrawable();
        bg.addState(new int[]{android.R.attr.state_focused},tile(c[6],c[2]));
        bg.addState(new int[]{android.R.attr.state_pressed},tile(c[6],0));
        bg.addState(new int[]{},tile(c[1],0));t.setBackground(bg);
        LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-1,-2);lp.bottomMargin=dp(6);body.addView(t,lp);
    }
    private void render(){
        Map<String,String> devices=hub.devices();
        List<Uri> trees=hub.trees();
        StringBuilder state=new StringBuilder().append(devices).append(trees).append(hub.hasTrash()).append(hub.binEnabled()).append(hub.enabled()).append(hub.code().isEmpty());
        state.append(hub.copyMiB()).append(hub.autoCopies()).append(hub.automatic()).append(hub.autoWritable()).append(SpaceAuto.allowed());
        for(String peer:devices.keySet())state.append(hub.connection(peer));
        if(status!=null){updateStatus();updateStorage();}
        if(previous.contentEquals(state))return;
        previous=state.toString();
        Object focus=body.getFocusedChild()==null?null:body.getFocusedChild().getTag();
        body.removeAllViews();
        LinearLayout header=new LinearLayout(this);header.setGravity(Gravity.CENTER_VERTICAL);
        ImageButton back=new ImageButton(this);
        back.setImageResource(getResources().getIdentifier("i_back","drawable",getPackageName()));
        back.setImageTintList(ColorStateList.valueOf(c[3]));back.setContentDescription("Назад");
        back.setOnClickListener(v->finish());
        StateListDrawable bg=new StateListDrawable();
        bg.addState(new int[]{android.R.attr.state_focused},tile(c[6],c[2]));bg.addState(new int[]{},tile(c[0],0));back.setBackground(bg);
        header.addView(back,dp(48),dp(48));
        TextView heading=text("Мои устройства",23,c[3]);heading.setTypeface(Typeface.DEFAULT_BOLD);header.addView(heading);
        body.addView(header);
        status=text("",14,c[4]);body.addView(status);updateStatus();
        boolean paired=!hub.code().isEmpty();
        boolean television=SpaceAccess.tv(this);
        if(paired){
            for(Map.Entry<String,String> e:devices.entrySet()){
                if(!hub.self().equals(e.getKey()))body.addView(text(e.getValue()+"  ·  "+hub.connection(e.getKey()),16,c[3]));
            }
        }
        if(!paired&&television)button("Подключить с телефона",()->SpacePair.show(this));
        if((!paired||hub.enabled())&&!television&&getPackageManager().hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY))
            button("Сканировать QR",()->SpacePair.scan(this));
        if(hub.enabled())button("Показать QR",()->SpacePair.invite(this));
        else if(!paired&&!television)button("Подключить новое устройство",()->{
            if(hub.code().isEmpty())hub.change(SpaceCode.fresh());
            SpacePair.invite(this);
        });
        title("Файлы этого устройства");
        storage=text("",14,c[4]);body.addView(storage);updateStorage();
        if(paired&&hub.enabled()){
            storage.setFocusable(true);
            storage.setOnClickListener(v->copyLimit());
            toggle("Автокопии на этом устройстве",hub.autoCopies(),on->{
                if(!on){hub.autoCopies(false);render();return;}
                new AlertDialog.Builder(this).setTitle("Сохранять оригиналы здесь?")
                    .setMessage("По прямому подключению в локальной сети «Заметки» будут сохранять новые и недавние файлы связанных устройств, начиная с последних. Лимит: "+limitTitle()+". Копии зашифрованы и доступны без интернета только здесь. Это не резерв всего архива.")
                    .setNegativeButton("Отмена",null)
                    .setPositiveButton("Включить",(d,w)->hub.autoCopies(true))
                    .setOnDismissListener(d->{previous="";render();}).show();
            });
            if(hub.autoCopies())body.addView(text("Только локальная сеть · Новые сверху. Отключение остановит синхронизацию, копии останутся здесь.",14,c[4]));
        }
        if(hub.automatic()&&SpaceAuto.allowed()){
            toggle("Общий доступ",true,on->{if(!on){hub.clearManual();hub.automatic(false);render();}});
            if(hub.enabled()){
                toggle("Разрешить удаление с других устройств",hub.autoWritable(),on->{hub.autoWrite(on);render();});
                if(hub.autoWritable())body.addView(text("Участники могут удалить оригинал. Действует корзина того устройства, с которого удаляют.",14,c[4]));
            }
            button("Исключения",()->SpaceAccess.exclusions(this));
        }else{
            button("Подключить файлы",()->SpaceAccess.request(this));
            body.addView(text("Подключённые устройства увидят фото, загрузки и другие общие файлы. Личные заметки останутся здесь.",14,c[4]));
            if(!hub.manualTrees().isEmpty()){
                if(!hub.prefs.getStringSet("write",Collections.emptySet()).isEmpty())
                    body.addView(text("Для части файлов по-прежнему разрешено удаление с других устройств.",14,c[4]));
                button("Отключить прежний доступ",()->{hub.clearManual();render();});
            }
        }
        toggle("Корзина",hub.binEnabled(),on->{hub.bin(on);render();});
        if(!hub.binEnabled())body.addView(text("После подтверждения оригинал удаляется без корзины.",14,c[4]));
        if(hub.binEnabled()&&hub.hasTrash())button("Открыть корзину",()->SpaceRemoval.trash(this));
        title(hub.name());
        button("Переименовать",this::rename);
        if(paired){
            button(hub.enabled()?"Приостановить обмен":"Возобновить обмен",()->{hub.pause(hub.enabled());render();});
            button("Отключить устройство",()->new AlertDialog.Builder(this).setTitle("Отключить устройство?")
                .setMessage("Обмен остановится. Зашифрованные копии этой группы на этом устройстве будут удалены. Оригиналы на других устройствах не изменятся.")
                .setNegativeButton("Отмена",null).setPositiveButton("Отключить",(d,w)->{
                    SpacePair.disconnect(hub);render();
                }).show());
        }
        if(focus!=null){
            View target=body.findViewWithTag(focus);
            if(target!=null)target.requestFocus();else back.requestFocus();
        }
    }
    private void toggle(String name,boolean checked,java.util.function.Consumer<Boolean> action){
        android.widget.Switch item=new android.widget.Switch(this);
        item.setTag(name);item.setChecked(checked);item.setText(name);item.setTextSize(16);item.setTextColor(c[3]);
        item.setMinHeight(dp(54));item.setPadding(dp(6),0,dp(9),0);item.setSwitchPadding(dp(14));
        StateListDrawable bg=new StateListDrawable();
        bg.addState(new int[]{android.R.attr.state_focused},tile(c[6],c[2]));
        bg.addState(new int[]{},tile(c[0],0));item.setBackground(bg);
        body.addView(item,-1,-2);item.setOnCheckedChangeListener((v,on)->action.accept(on));
    }
    private String limitTitle(){
        return hub.copyMiB()==512?"512 МиБ":hub.copyMiB()/1024+" ГиБ";
    }
    private void copyLimit(){
        String[] options={"512 МиБ","2 ГиБ","8 ГиБ"};
        new AlertDialog.Builder(this).setTitle("Лимит копий здесь")
            .setSingleChoiceItems(options,Arrays.asList(options).indexOf(limitTitle()),(d,i)->{
                hub.copyLimit(new int[]{512,2048,8192}[i]);d.dismiss();render();
            }).setNegativeButton("Отмена",null).show();
    }
    private void updateStorage(){
        if(storage==null||reading)return;
        reading=true;
        hub.storageSummary(value->{
            reading=false;
            if(!isFinishing()&&!isDestroyed()&&storage!=null)storage.setText(value+(hub.enabled()?"\nИзменить лимит · резерв 128 МиБ":""));
        });
    }
    private void updateStatus(){
        String s=hub.status();status.setText(s);status.setVisibility(s.isEmpty()?View.GONE:View.VISIBLE);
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
}
