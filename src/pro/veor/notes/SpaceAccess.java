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
    private static final int ALL_FILES_LEGACY=8329;
    static boolean needsFiles(Activity a){return SpaceHub.get(a).visibleTrees().isEmpty();}
    static void request(Activity a){
        if(SpaceAuto.allowed(a)){SpaceHub.get(a).scanVisibleIfDue(0);return;}
        if(android.os.Build.VERSION.SDK_INT<30){
            if(a.checkSelfPermission(android.Manifest.permission.READ_EXTERNAL_STORAGE)==PackageManager.PERMISSION_GRANTED)
                toast(a,"Android ограничивает просмотр общего хранилища. Ранее подключённые файлы остаются доступны.");
            else a.requestPermissions(new String[]{android.Manifest.permission.READ_EXTERNAL_STORAGE},ALL_FILES_LEGACY);
            return;
        }
        try{
            a.startActivity(new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,Uri.parse("package:"+a.getPackageName())));
        }catch(RuntimeException missing){
            try{a.startActivity(new Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION));}
            catch(RuntimeException unsupported){toast(a,"Android не открыл настройки. Доступ можно проверить в настройках «Заметок».");}
        }
    }
    static boolean permissionResult(Activity a,int code){
        if(code!=ALL_FILES_LEGACY)return false;
        if(SpaceAuto.allowed(a))SpaceHub.get(a).scanVisibleIfDue(0);
        else toast(a,"Доступ к общим файлам не предоставлен.");
        return true;
    }
    private static void toast(Activity a,String text){Toast.makeText(a,text,Toast.LENGTH_LONG).show();}

    static void exclusions(Activity a){
        SpaceHub h=SpaceHub.get(a);
        String group=h.code();
        new Thread(()->{
            Set<String> names=new TreeSet<>(SpaceAuto.folders(a.getApplicationContext()));
            a.runOnUiThread(()->{
                if(a.isFinishing()||a.isDestroyed()||!group.equals(h.code())||!SpaceAuto.allowed(a))return;
                Set<String> hidden=new HashSet<>(h.prefs.getStringSet("auto-hidden",Collections.emptySet()));
                names.addAll(hidden);
                String[] rows=names.toArray(new String[0]);
                if(rows.length==0){Toast.makeText(a,"Нет папок для исключения",Toast.LENGTH_SHORT).show();return;}
                boolean[] checked=new boolean[rows.length];
                for(int i=0;i<rows.length;i++)checked[i]=hidden.contains(rows[i]);
                new AlertDialog.Builder(a).setTitle("Не показывать на всех устройствах")
                    .setMultiChoiceItems(rows,checked,(d,i,on)->{if(on)hidden.add(rows[i]);else hidden.remove(rows[i]);})
                    .setNegativeButton("Отмена",null)
                    .setPositiveButton("Готово",(d,w)->{if(SpaceAuto.allowed(a)&&group.equals(h.code()))h.exclude(hidden);}).show();
            });
        },"space-exclusions").start();
    }
}
