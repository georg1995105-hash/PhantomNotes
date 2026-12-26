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
                // Keep Android's native multiple-choice/confirmation behavior; only
                // replace the tiny two-line presentation on touch devices.
                if(!SpaceAccess.tv(a))d.getListView().setAdapter(new TrashRows(a,list,names,selected,hub,group));
                d.getButton(-3).setTextColor(Color.luminance(MainActivity.spacePalette(a)[0])>.5?0xff963f2f:0xffff9389);
            });
        });
    }
    private static final class TrashRows extends BaseAdapter {
        final Activity a; final List<SpaceFile> files; final Map<String,String> names;
        final boolean[] selected; final SpaceHub hub; final String group;
        TrashRows(Activity a,List<SpaceFile> files,Map<String,String> names,boolean[] selected,SpaceHub hub,String group){
            this.a=a;this.files=files;this.names=names;this.selected=selected;this.hub=hub;this.group=group;
        }
        public int getCount(){return files.size();}
        public SpaceFile getItem(int i){return files.get(i);}
        public long getItemId(int i){return i;}
        public android.view.View getView(int i,android.view.View old,android.view.ViewGroup parent){
            TrashRow r=old instanceof TrashRow?(TrashRow)old:new TrashRow(a);
            r.bind(files.get(i),names.get(files.get(i).device),selected[i],hub,group);
            return r;
        }
    }
    private static final class TrashRow extends LinearLayout implements Checkable {
        final ImageView picture;
        final TextView name,detail; final CheckBox mark; final Activity a;
        int dp(float v){return Math.round(v*getResources().getDisplayMetrics().density);}
        int boxDp(){android.content.res.Configuration c=getResources().getConfiguration();return SpaceUiCatalog.touchListIconDp(c.smallestScreenWidthDp,c.screenWidthDp);}
        TrashRow(Activity owner){
            super(owner);a=owner;setGravity(android.view.Gravity.CENTER_VERTICAL);
            setPadding(dp(12),dp(6),dp(8),dp(6));
            picture=new ImageView(owner);picture.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
            addView(picture,dp(boxDp()),dp(boxDp()));
            LinearLayout words=new LinearLayout(owner);words.setOrientation(VERTICAL);
            words.setPadding(dp(12),0,dp(4),0);addView(words,new LayoutParams(0,-2,1));
            name=new TextView(owner);name.setTextSize(16);name.setMaxLines(2);name.setEllipsize(android.text.TextUtils.TruncateAt.END);words.addView(name);
            detail=new TextView(owner);detail.setTextSize(13);detail.setMaxLines(3);detail.setEllipsize(android.text.TextUtils.TruncateAt.END);words.addView(detail);
            mark=new CheckBox(owner);mark.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);mark.setFocusable(false);mark.setClickable(false);
            addView(mark,dp(40),dp(48));
        }
        public void setChecked(boolean value){mark.setChecked(value);}
        public boolean isChecked(){return mark.isChecked();}
        public void toggle(){setChecked(!isChecked());}
        void bind(SpaceFile f,String device,boolean on,SpaceHub hub,String group){
            int k=SpaceUiCatalog.kind(f);boolean media=k==SpaceUiCatalog.PHOTO||k==SpaceUiCatalog.VIDEO;
            android.view.ViewGroup.LayoutParams lp=picture.getLayoutParams();int side=dp(boxDp());if(lp.width!=side||lp.height!=side){lp.width=side;lp.height=side;picture.setLayoutParams(lp);}
            String type=SpaceUiCatalog.TITLES[k], size=f.size<0?"":android.text.format.Formatter.formatShortFileSize(a,f.size);
            name.setText(f.name);detail.setText(type+(size.isEmpty()?"":" · "+size)+(device==null?"":" · "+device));
            setContentDescription(f.name+", "+detail.getText());setChecked(on);
            String icon=k==SpaceUiCatalog.PHOTO?"space_photo":k==SpaceUiCatalog.VIDEO?"space_video":k==SpaceUiCatalog.APP?"space_app":k==SpaceUiCatalog.ARCHIVE?"space_archive":"space_doc";
            picture.setScaleType(ImageView.ScaleType.CENTER_INSIDE);picture.setImageResource(getResources().getIdentifier(icon,"drawable",a.getPackageName()));
            // The bin must not reopen an original, wake a peer, or bypass a privacy
            // guard to produce a thumbnail. Reuse an existing local thumbnail only.
            if(media&&f.local&&hub.binEnabled()&&group.equals(hub.code())&&
                    !f.binStamp.isEmpty()&&f.binStamp.equals(hub.stamp(f))){
                SpaceFiles.Preview cached=SpaceFiles.cachedPreview(f.stamped(""));
                if(cached!=null){picture.setScaleType(ImageView.ScaleType.CENTER_CROP);picture.setImageBitmap(cached.image);}
            }
        }
    }

    private static List<SpaceFile> filter(List<SpaceFile> list,boolean[] selected){
        List<SpaceFile> subset=new ArrayList<>();
        for(int i=0;i<list.size();i++)if(selected[i])subset.add(list.get(i));
        return subset.isEmpty()?list:subset;
    }
}
