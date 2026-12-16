package pro.veor.notes;

import android.app.*;
import android.content.*;
import android.graphics.Color;
import android.net.Uri;
import android.provider.MediaStore;
import android.widget.*;
import java.util.*;
import java.util.concurrent.*;

final class SpaceRemoval {
    private static final ExecutorService worker=Executors.newSingleThreadExecutor();
    private static final int MEDIA=7215;
    private static final int RESTORE=0,TRASH=1,PURGE=2,DELETE=3;

    static void show(Activity a,List<SpaceFile> selected){
        if(selected.isEmpty())return;
        SpaceHub hub=SpaceHub.get(a);
        confirm(a,new ArrayList<>(selected),hub.binEnabled()?TRASH:DELETE,hub.code());
    }
    private static void confirm(Activity a,List<SpaceFile> files,int action,String group){
        if(files.isEmpty()||a.isFinishing()||a.isDestroyed())return;
        boolean bin=action==TRASH;
        String subject=files.size()==1?"«"+SpaceFiles.displayName(files.get(0).name)+"»":"Выбрано файлов: "+files.size();
        String message=subject+"\n\n"+(bin?"Файлы можно будет восстановить из корзины.":
            "Оригиналы будут удалены с устройств-источников без возможности восстановления.");
        AlertDialog d=new AlertDialog.Builder(a).setTitle(bin?"Переместить в корзину?":"Удалить навсегда?")
            .setMessage(message).setNegativeButton("Отмена",null)
            .setPositiveButton(bin?"В корзину":"Удалить навсегда",(ignored,w)->{
                SpaceHub hub=SpaceHub.get(a);
                if(!group.equals(hub.code())||hub.binEnabled()!=(action!=DELETE)){
                    notice(a,"Настройки изменились. Проверьте выбор.");return;
                }
                apply(a,files,action,group);
            }).show();
        if(!bin)d.getButton(-1).setTextColor(Color.luminance(MainActivity.spacePalette(a)[0])>.5?0xff963f2f:0xffff9389);
        if(SpaceAccess.tv(a))d.getButton(AlertDialog.BUTTON_NEGATIVE).requestFocus();
    }
    private static void notice(Activity a,String msg){
        a.runOnUiThread(()->Toast.makeText(a.getApplicationContext(),msg,Toast.LENGTH_LONG).show());
    }
    private static void apply(Activity a,List<SpaceFile> files,int action,String group){
        SpaceHub hub=SpaceHub.get(a);
        worker.execute(()->{
            List<SpaceFile> media=new ArrayList<>();
            int problem=0,done=0;
            for(SpaceFile f:files){
                int result;
                try{result=hub.manage(f,action,f.binStamp,group);}
                catch(RuntimeException e){result=3;}
                if(result==4&&f.local){
                    if(media.size()<1000)media.add(f);else problem=7;
                }else if(result==0)done++;
                else if(problem==0||result==6)problem=result;
                if(result==6)break;
            }
            if(done>0&&action>=PURGE)hub.scan();
            if(problem!=0||done>0){
                String msg=(action==RESTORE?"Восстановлено":action==TRASH?"В корзине":"Удалено оригиналов")+" · "+done;
                if(problem==1)msg+=". В «Моих устройствах» на источнике включите «Разрешить удаление с других устройств».";
                if(problem==2)msg+=". Список изменился. Проверьте выбор.";
                if(problem==3)msg+=". Проверьте доступ к файлам.";
                if(problem==5)msg+=". Устройство не в сети.";
                if(problem==6)msg+=". Связь прервалась, результат не подтверждён. Проверьте список.";
                if(problem==7)msg+=". Остальные файлы медиатеки можно удалить следующей группой.";
                if(problem==8)msg+=". Версия файла изменилась. Верните его из корзины и проверьте перед удалением.";
                notice(a,msg);
            }
            if(!media.isEmpty())askAndroid(a,hub,media,action,group);
        });
    }
    private static void askAndroid(Activity a,SpaceHub hub,List<SpaceFile> files,int action,String group){
        if(android.os.Build.VERSION.SDK_INT<30){
            notice(a,"На этом Android удаляйте оригиналы в системной галерее.");return;
        }
        List<Uri> uris=new ArrayList<>();
        Set<String> pending=new HashSet<>();
        for(SpaceFile f:files){
            if(!hub.stamp(f).equals(f.binStamp)||!SpaceDelete.matchesMedia(hub.app,f)){
                notice(a,"Список медиатеки изменился. Проверьте выбор.");return;
            }
            uris.add(f.uri);pending.add(f.id+"|"+f.uri.toString());
        }
        a.runOnUiThread(()->{
            try{
                if(a.isFinishing()||a.isDestroyed()||!group.equals(hub.code())||hub.binEnabled()!=(action==PURGE))
                    throw new IllegalStateException();
                for(SpaceFile f:files)if(!hub.stamp(f).equals(f.binStamp))throw new IllegalStateException();
                PendingIntent intent=MediaStore.createDeleteRequest(a.getContentResolver(),uris);
                hub.prefs.edit().putStringSet("media-pending",pending).apply();
                a.startIntentSenderForResult(intent.getIntentSender(),MEDIA,null,0,0,0);
            }catch(Exception e){notice(a,"Не удалось открыть запрос Android. Проверьте доступ к медиатеке.");}
        });
    }
    static boolean result(Activity a,int request,int result){
        if(request!=MEDIA)return false;
        SpaceHub hub=SpaceHub.get(a);
        Set<String> pending=hub.prefs.getStringSet("media-pending",Collections.emptySet());
        hub.prefs.edit().remove("media-pending").apply();
        if(result!=Activity.RESULT_OK)notice(a,"Удаление из медиатеки отменено");
        else worker.execute(()->{
            for(String value:pending){
                int delimiter=value.indexOf('|');
                if(delimiter<1)continue;
                Uri uri=Uri.parse(value.substring(delimiter+1));
                if(!MediaStore.AUTHORITY.equals(uri.getAuthority()))continue;
                try(android.database.Cursor row=hub.app.getContentResolver().query(uri,new String[]{"_id"},null,null,null)){
                    if(row!=null&&!row.moveToFirst())hub.forgetDeleted(value.substring(0,delimiter));
                }catch(RuntimeException ignored){}
            }
            hub.scan();
        });
        return true;
    }
    static void trash(Activity a){
        SpaceHub hub=SpaceHub.get(a);
        String group=hub.code();
        worker.execute(()->{
            List<SpaceFile> list=hub.trashFiles();
            Map<String,String> names=hub.devices();
            list.sort((x,y)->Long.compare(y.date,x.date));
            String[] labels=new String[list.size()];
            boolean[] selected=new boolean[list.size()];
            for(int i=0;i<list.size();i++){
                SpaceFile f=list.get(i);
                labels[i]=f.name+"\n"+names.get(f.device)+" · "+f.path;
            }
            a.runOnUiThread(()->{
                if(a.isFinishing()||a.isDestroyed()||!hub.binEnabled()||!group.equals(hub.code()))return;
                AlertDialog.Builder b=new AlertDialog.Builder(a).setTitle("Корзина").setNegativeButton("Закрыть",null);
                if(list.isEmpty()){b.setMessage("В корзине пока нет файлов.").show();return;}
                AlertDialog d=b.setMultiChoiceItems(labels,selected,(dialog,i,on)->{
                    selected[i]=on;
                    boolean any=false;
                    for(boolean value:selected)if(value){any=true;break;}
                    AlertDialog current=(AlertDialog)dialog;
                    current.getButton(-1).setText(any?"Вернуть":"Вернуть всё");
                    current.getButton(-3).setText(any?"Удалить":"Очистить");
                }).setPositiveButton("Вернуть всё",(dialog,w)->apply(a,filter(list,selected),RESTORE,group))
                  .setNeutralButton("Очистить",(dialog,w)->confirm(a,filter(list,selected),PURGE,group)).show();
                d.getButton(-3).setTextColor(Color.luminance(MainActivity.spacePalette(a)[0])>.5?0xff963f2f:0xffff9389);
            });
        });
    }
    private static List<SpaceFile> filter(List<SpaceFile> list,boolean[] selected){
        List<SpaceFile> subset=new ArrayList<>();
        for(int i=0;i<list.size();i++)if(selected[i])subset.add(list.get(i));
        return subset.isEmpty()?list:subset;
    }
}
