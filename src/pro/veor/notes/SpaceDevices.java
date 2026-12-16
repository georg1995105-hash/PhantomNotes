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
    private boolean reading,readAgain,openCopies,checking;
    static void copies(Activity a){a.startActivity(new Intent(a,SpaceDevices.class).putExtra("show-copies",true));}
    private final Runnable changed=this::render;
    static void show(Activity a,int[] colors){a.startActivity(new Intent(a,SpaceDevices.class));}
    private int dp(int x){return Math.round(getResources().getDisplayMetrics().density*x);}
    private void toast(String msg){Toast.makeText(this,msg,Toast.LENGTH_LONG).show();}
    public void onCreate(Bundle b){
        MainActivity.spaceTheme(this);super.onCreate(b);
        if(getSharedPreferences("settings",MODE_PRIVATE).getBoolean("app_lock",false)){finish();return;}
        c=MainActivity.spacePalette(this);hub=SpaceHub.get(this);
        openCopies=b==null&&getIntent().getBooleanExtra("show-copies",false);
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
            if(openCopies){
                openCopies=false;
                if(hub.enabled()&&!hub.allCopies())confirmAll();
            }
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
        StringBuilder state=new StringBuilder().append(devices).append(trees).append(hub.hasTrash()).append(hub.binEnabled()).append(hub.enabled()).append(hub.code().isEmpty()).append(hub.cloudOnly());
        state.append(hub.copyMiB()).append(hub.autoCopies()).append(hub.allCopies()).append(hub.automatic()).append(hub.autoWritable()).append(SpaceAuto.allowed(this));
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
        if(hub.cloudOnly())button("Вернуть локальный обмен",()->new AlertDialog.Builder(this)
            .setTitle("Включить локальную сеть?")
            .setMessage("Облачная синхронизация будет приостановлена. Для прямого обмена снова включится фоновое уведомление. Прежняя группа сохранена.")
            .setNegativeButton("Отмена",null).setPositiveButton("Включить",(d,i)->{
                try{SpaceCloudConfig.pause(this);SpaceCloudJobs.cancel(this);hub.resumeLAN();render();}
                catch(java.io.IOException failure){Toast.makeText(this,"Не удалось остановить облако",Toast.LENGTH_LONG).show();}
            }).show());
        if(!paired&&television)button("Подключить с телефона",()->SpacePair.show(this));
        if(!hub.cloudOnly()&&(!paired||hub.enabled())&&!television&&getPackageManager().hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY))
            button("Сканировать QR",()->SpacePair.scan(this));
        if(hub.enabled()&&!hub.cloudOnly())button("Показать QR",()->SpacePair.invite(this));
        else if(!paired&&!television)button("Подключить новое устройство",()->{
            if(hub.code().isEmpty())hub.change(SpaceCode.fresh());
            SpacePair.invite(this);
        });
        button("Облако",()->startActivity(new Intent(this,SpaceCloudSettings.class)));
        if(hub.cloudOnly()){
            if(storage!=null)storage.setVisibility(View.GONE);
            body.addView(text("При облачной привязке локальный обмен приостановлен. Оригиналы остаются на устройстве.",14,c[4]));
            if(hub.automatic()&&SpaceAuto.allowed(this))button("Исключения",()->SpaceAccess.exclusions(this));
            if(television){View cloud=body.findViewWithTag("Облако");if(cloud!=null)cloud.post(cloud::requestFocus);}
            return;
        }
        title(paired?"Копии без сети":"Файлы этого устройства");
        storage=text("",14,c[4]);body.addView(storage);updateStorage();
        if(paired&&hub.enabled()){
            storage.setFocusable(true);
            storage.setOnClickListener(v->{if(hub.allCopies())confirmAll();else copyLimit();});
            toggle("Все файлы без сети",hub.allCopies(),on->{
                if(on)confirmAll();
                else{hub.autoCopies(false);render();}
            });
            if(!hub.allCopies())toggle("Только недавние файлы",hub.autoCopies(),on->{
                if(!on){hub.autoCopies(false);render();return;}
                new AlertDialog.Builder(this).setTitle("Сохранять оригиналы здесь?")
                    .setMessage("По прямому подключению в локальной сети «Заметки» будут сохранять новые и недавние файлы связанных устройств, начиная с последних. Лимит: "+limitTitle()+". Копии зашифрованы и доступны без интернета только здесь. Это не резерв всего архива.")
                    .setNegativeButton("Отмена",null)
                    .setPositiveButton("Включить",(d,w)->hub.autoCopies(true))
                    .setOnDismissListener(d->{previous="";render();}).show();
            });
            body.addView(text(hub.autoCopies()?
                    "Загрузка в общей сети Wi-Fi. При отключении автокопий сохранённые файлы останутся здесь.":
                    "Без копии файл открывается только при связи с другим устройством.",14,c[4]));
        }
        if(hub.automatic()&&SpaceAuto.allowed(this)){
            toggle("Общий доступ",true,on->{if(!on){hub.clearManual();hub.automatic(false);render();}});
            if(hub.enabled()&&!hub.cloudOnly()&&android.os.Build.VERSION.SDK_INT>=30){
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
        }else if(television){
            View cloud=body.findViewWithTag("Облако");if(cloud!=null)cloud.post(cloud::requestFocus);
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
    private void confirmAll(){
        if(checking)return;
        checking=true;
        int session=hub.session();
        hub.copyPlan(plan->{
            checking=false;
            if(isDestroyed()||isFinishing()||session!=hub.session()||!hub.enabled())return;
            String message=plan.description()+"\n\n";
            if(plan.limitMiB>0){
                message+="Сохранять на этом устройстве все нынешние и новые файлы из общего доступа по локальной сети? "
                        +"Копии зашифрованы. Лимит: "+SpaceHub.volume(plan.limitMiB*SpaceOffline.MIB)+". Оставим не менее 1 ГиБ.";
                if(plan.remaining>plan.limitMiB*SpaceOffline.MIB-plan.used)message+="\n\nМеста может не хватить. Сохраним только те файлы, которые поместятся.";
                if(plan.excluded>0)message+="\nУдалённые вручную копии не будут загружены заново.";
                if(plan.oversized+plan.unknown>0)message+="\nФайлы без размера и больше 64 ГиБ пропустим.";
            }else message+="Для копий нужно освободить место. Оставим не менее 1 ГиБ.";
            AlertDialog.Builder confirm=new AlertDialog.Builder(this).setTitle("Все файлы без сети")
                .setMessage(message).setNegativeButton("Отмена",null)
                .setOnDismissListener(d->{previous="";render();});
            if(plan.limitMiB>0)confirm.setPositiveButton(hub.allCopies()?"Обновить лимит":"Включить",(d,w)->{
                if(session==hub.session()&&hub.enabled())hub.allCopies(plan.limitMiB);
            });
            confirm.show();
        });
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
        if(hub.cloudOnly()||storage==null)return;
        if(reading){readAgain=true;return;}
        reading=true;readAgain=false;
        hub.storageSummary(value->{
            reading=false;
            if(isFinishing()||isDestroyed()||storage==null)return;
            if(readAgain)updateStorage();
            if(storage==null||hub.cloudOnly())return;
            storage.setText(value+(!hub.enabled()?"":hub.allCopies()?"\nПроверить лимит · резерв 1 ГиБ":"\nИзменить лимит · резерв 128 МиБ"));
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
