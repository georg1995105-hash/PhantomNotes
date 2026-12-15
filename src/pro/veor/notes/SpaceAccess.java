package pro.veor.notes;

import android.app.*;
import android.content.*;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.net.Uri;
import android.provider.Settings;
import android.widget.Toast;
import java.util.*;

final class SpaceAccess {
    static boolean tv(Activity a){
        return (a.getResources().getConfiguration().uiMode&Configuration.UI_MODE_TYPE_MASK)==Configuration.UI_MODE_TYPE_TELEVISION
            ||a.getPackageManager().hasSystemFeature(PackageManager.FEATURE_LEANBACK)
            ||!a.getPackageManager().hasSystemFeature(PackageManager.FEATURE_TOUCHSCREEN);
    }
    static boolean needsFiles(Activity a){
        return !SpaceHub.get(a).automatic()||!SpaceAuto.allowed();
    }
    static void request(Activity a){
        SpaceHub h=SpaceHub.get(a);
        if(SpaceAuto.allowed()){activate(h);return;}
        h.prefs.edit().putString("auto-request",SpaceCode.hex(SpaceCode.digest(h.code()))).apply();
        try{
            a.startActivity(new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,Uri.parse("package:"+a.getPackageName())));
        }catch(RuntimeException missing){
            try{a.startActivity(new Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION));}
            catch(RuntimeException unsupported){
                h.prefs.edit().remove("auto-request").apply();
                Toast.makeText(a,"Android не открыл настройки. Разрешите «Заметкам» доступ ко всем файлам в настройках устройства.",Toast.LENGTH_LONG).show();
            }
        }
    }
    private static void activate(SpaceHub h){
        h.prefs.edit().remove("auto-request").apply();
        h.automatic(true);
        h.clearManual();
        h.refresh();
    }
    static void resume(Activity a){
        if(a.isFinishing()||a.isDestroyed())return;
        SpaceHub h=SpaceHub.get(a);
        String requested=h.prefs.getString("auto-request",null);
        if(requested!=null){
            h.prefs.edit().remove("auto-request").apply();
            if(requested.equals(SpaceCode.hex(SpaceCode.digest(h.code())))&&SpaceAuto.allowed())activate(h);
            return;
        }
        if(h.automatic()&&!SpaceAuto.allowed()){
            h.autoWrite(false);
            h.scan();
        }
        if(!(a instanceof SpaceActivity))return;
        if(h.code().isEmpty()){
            if(tv(a)&&!h.prefs.getBoolean("tv-asked",false)){
                h.prefs.edit().putBoolean("tv-asked",true).apply();
                SpacePair.show(a);
            }
            return;
        }
        if(!h.automatic()&&!h.prefs.getBoolean("auto-offered",false)){
            h.prefs.edit().putBoolean("auto-offered",true).apply();
            offer(a);
        }
    }
    static void offer(Activity a){
        SpaceHub hub=SpaceHub.get(a);
        boolean legacy=!hub.manualTrees().isEmpty();
        new AlertDialog.Builder(a).setTitle("Открыть файлы этого устройства?")
            .setMessage("Все подключённые устройства увидят фото, видео, загрузки и другие файлы общего хранилища. Личные заметки останутся здесь. В новом режиме удаление с других устройств по умолчанию выключено.")
            .setPositiveButton("Разрешить",(d,w)->request(a))
            .setNegativeButton(legacy?"Оставить как есть":"Только смотреть",null).show();
    }
    static void exclusions(Activity a){
        SpaceHub h=SpaceHub.get(a);
        String group=h.code();
        new Thread(()->{
            Set<String> names=new TreeSet<>(SpaceAuto.folders(a.getApplicationContext()));
            a.runOnUiThread(()->{
                if(a.isFinishing()||a.isDestroyed()||!group.equals(h.code())||!h.automatic())return;
                Set<String> hidden=new HashSet<>(h.prefs.getStringSet("auto-hidden",Collections.emptySet()));
                names.addAll(hidden);
                String[] rows=names.toArray(new String[0]);
                if(rows.length==0){Toast.makeText(a,"Нет папок для исключения",Toast.LENGTH_SHORT).show();return;}
                boolean[] checked=new boolean[rows.length];
                for(int i=0;i<rows.length;i++)checked[i]=hidden.contains(rows[i]);
                new AlertDialog.Builder(a).setTitle("Не показывать на всех устройствах")
                    .setMultiChoiceItems(rows,checked,(d,i,on)->{if(on)hidden.add(rows[i]);else hidden.remove(rows[i]);})
                    .setNegativeButton("Отмена",null)
                    .setPositiveButton("Готово",(d,w)->{if(h.automatic()&&group.equals(h.code()))h.exclude(hidden);}).show();
            });
        },"space-exclusions").start();
    }
}
