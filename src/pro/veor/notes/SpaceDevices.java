package pro.veor.notes;

import android.Manifest;
import android.app.*;
import android.content.*;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.graphics.*;
import android.graphics.drawable.*;
import android.net.Uri;
import android.os.*;
import android.provider.DocumentsContract;
import android.text.*;
import android.view.*;
import android.widget.*;
import com.google.zxing.*;
import com.google.zxing.common.BitMatrix;
import com.google.zxing.qrcode.QRCodeWriter;
import java.util.*;

public final class SpaceDevices extends Activity {
    private static final int TREE=101,SCAN=102,WRITE_TREE=106;
    private static final String STORAGE="com.android.externalstorage.documents";
    private Uri pendingTree;
    private String pendingGroup;
    private final Set<Uri> writeGrants=new HashSet<>();
    private SpaceHub hub;
    private int[] c;
    private LinearLayout body;
    private String previous="";
    private TextView status;
    private final Runnable changed=this::render;
    static void show(Activity a,int[] colors){a.startActivity(new Intent(a,SpaceDevices.class));}
    private int dp(int x){return Math.round(getResources().getDisplayMetrics().density*x);}
    private void toast(String msg){Toast.makeText(this,msg,Toast.LENGTH_LONG).show();}
    public void onCreate(Bundle b){
        MainActivity.spaceTheme(this);super.onCreate(b);
        if(getSharedPreferences("settings",MODE_PRIVATE).getBoolean("app_lock",false)){finish();return;}
        c=MainActivity.spacePalette(this);hub=SpaceHub.get(this);
        if(b!=null&&b.getString("writeTree")!=null){
            pendingTree=Uri.parse(b.getString("writeTree"));
            pendingGroup=b.getString("writeGroup");
        }
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        getWindow().setStatusBarColor(c[0]);getWindow().setNavigationBarColor(c[0]);
        if(Color.luminance(c[0])>.5)getWindow().getDecorView().setSystemUiVisibility(8208);
        ScrollView scroll=new ScrollView(this);scroll.setBackgroundColor(c[0]);
        body=new LinearLayout(this);body.setOrientation(LinearLayout.VERTICAL);
        int margin=Math.max(dp(18),(getResources().getDisplayMetrics().widthPixels-dp(660))/2);
        body.setPadding(margin,dp(16),margin,dp(40));
        scroll.addView(body);setContentView(scroll);
    }
    @Override protected void onSaveInstanceState(Bundle out){
        if(pendingTree!=null){
            out.putString("writeTree",pendingTree.toString());
            out.putString("writeGroup",pendingGroup);
        }
        super.onSaveInstanceState(out);
    }
    public void onResume(){
        super.onResume();
        if(hub!=null){
            refreshGrants();
            previous="";render();
        }
    }
    private void refreshGrants(){
        writeGrants.clear();
        try{
            for(UriPermission permission:getContentResolver().getPersistedUriPermissions())
                if(permission.isReadPermission()&&permission.isWritePermission())writeGrants.add(permission.getUri());
        }catch(RuntimeException ignored){writeGrants.clear();}
    }
    private boolean canDelete(Uri tree){return writeGrants.contains(tree)&&storageTree(tree)&&hub.writable(tree);}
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
        TextView t=text(value,16,c[2]);t.setFocusable(true);t.setMinHeight(dp(54));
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
        for(Uri uri:trees)state.append(canDelete(uri));
        for(String peer:devices.keySet())state.append(hub.connection(peer));
        if(status!=null)updateStatus();
        if(previous.contentEquals(state))return;
        previous=state.toString();
        int focus=body.indexOfChild(body.getFocusedChild());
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
        if(hub.code().isEmpty()){
            title("Подключить устройство");
            body.addView(text("Покажите код на одном устройстве и отсканируйте его на остальных. По умолчанию общие папки доступны только для чтения.",15,c[4]));
            button("Создать в домашней сети",()->{join(SpaceCode.fresh());showCode();});
        }else{
            title(hub.code().contains("/")?"Домашняя сеть и интернет":"Домашняя сеть");
            button(hub.enabled()?"Приостановить обмен":"Возобновить обмен",()->{hub.pause(hub.enabled());render();});
            button("Показать QR-код",this::showCode);
            for(Map.Entry<String,String> e:devices.entrySet())if(!hub.self().equals(e.getKey()))
                body.addView(text(e.getValue()+"  ·  "+hub.connection(e.getKey()),16,c[3]));
        }
        if(getPackageManager().hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY))button("Сканировать QR-код",this::scan);
        button("Ввести код",()->input(true));
        title("Папки на этом устройстве");
        body.addView(text("По умолчанию папки доступны только для чтения. Нажмите на папку, чтобы разрешить участникам удалять файлы с любого подключённого устройства. Личные заметки не передаются.",15,c[4]));
        for(Uri uri:trees){
            if(SpaceLibrary.isSource(uri)){
                String name=uri.equals(SpaceLibrary.PHOTOS)?"Фотографии":"Видеозаписи";
                button(name+(SpaceLibrary.allowed(this,uri)?"":" · Нет доступа")+"   ·   Убрать",()->removeSource(uri,name));
            }else{
                String path=DocumentsContract.getTreeDocumentId(uri);
                button(path+"\n"+(canDelete(uri)?"Удаление разрешено всем участникам":"Только чтение"),()->folderMenu(uri,path));
            }
        }
        button("＋  Выбрать папку",this::addFolder);
        button("Фото и видео устройства",this::mediaSources);
        body.addView(text("Удалить фото и видео из галереи можно только на исходном устройстве с подтверждением Android. Для удаления с других устройств добавьте папку и разрешите удаление.",14,c[4]));
        title("Удаление файлов");
        android.widget.Switch bin=new android.widget.Switch(this);
        bin.setChecked(hub.binEnabled());bin.setText("Корзина");bin.setTextSize(17);bin.setTextColor(c[3]);
        bin.setMinHeight(dp(54));bin.setPadding(dp(6),0,dp(9),0);bin.setSwitchPadding(dp(14));
        body.addView(bin,-1,-2);
        bin.setOnCheckedChangeListener((v,on)->{hub.bin(on);render();});
        body.addView(text(hub.binEnabled()?"Файлы из корзины можно вернуть. При её очистке выбранные оригиналы удаляются с устройств, где они хранятся. Другие копии сохраняются.":
            "Кнопка «Удалить» сразу удаляет выбранный оригинал с исходного устройства. Другие копии сохраняются. Чтобы вернуть файлы из корзины, включите её снова.",14,c[4]));
        if(hub.binEnabled()&&hub.hasTrash())button("Открыть корзину",()->SpaceRemoval.trash(this));
        title("Это устройство");
        button(hub.name()+"   ·   Переименовать",()->input(false));
        if(!hub.code().isEmpty()){
            body.addView(text("Для работы с выключенным экраном разрешите «Заметкам» работу в фоне и автозапуск. На Huawei и vivo это может потребоваться отдельно.",14,c[4]));
            button("Настройки приложения",()->{
                try{startActivity(new Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,Uri.parse("package:"+getPackageName())));}
                catch(Exception e){toast("Откройте настройки приложений на устройстве");}
            });
            button("Отключить это устройство",()->confirm(""));
        }
        if(focus>=0&&focus<body.getChildCount())body.getChildAt(focus).requestFocus();
    }
    private void updateStatus(){
        String s=hub.status();status.setText(s);status.setVisibility(s.isEmpty()?View.GONE:View.VISIBLE);
    }
    private static boolean storageTree(Uri uri){
        if(uri==null||!"content".equals(uri.getScheme())||!STORAGE.equals(uri.getAuthority())
                ||!DocumentsContract.isTreeUri(uri))return false;
        try{
            String id=DocumentsContract.getTreeDocumentId(uri);
            int colon=id.indexOf(':');
            return colon>0&&colon<id.length()-1&&DocumentsContract.buildTreeDocumentUri(STORAGE,id).equals(uri);
        }catch(IllegalArgumentException ex){return false;}
    }
    private void removeSource(Uri uri,String name){
        new AlertDialog.Builder(this).setTitle("Убрать источник?")
            .setMessage(name+"\nФайлы останутся на устройстве. Если подключена родительская папка, будут действовать её права, включая разрешение на удаление. Фото и видео могут остаться доступны через галерею.").setNegativeButton("Отмена",null)
            .setPositiveButton("Убрать",(d,w)->{hub.setTree(uri,false);render();}).show();
    }
    private void folderMenu(Uri tree,String path){
        if(!storageTree(tree)){
            new AlertDialog.Builder(this).setTitle(path)
                .setMessage("Для этой папки доступно только чтение. Чтобы разрешить удаление, выберите папку в хранилище этого устройства.")
                .setNegativeButton("Закрыть",null)
                .setPositiveButton("Убрать из Пространства",(d,w)->removeSource(tree,path)).show();
            return;
        }
        boolean enabled=canDelete(tree);
        String permission=enabled?"Отключить удаление":"Разрешить удаление";
        new AlertDialog.Builder(this).setTitle(path)
            .setItems(new String[]{permission,"Убрать из Пространства"},(d,index)->{
                if(index==1){removeSource(tree,path);return;}
                if(enabled){
                    hub.writable(tree,false);
                    previous="";render();
                }else askWrite(tree,path);
            }).setNegativeButton("Отмена",null).show();
    }
    private String groupId(){return SpaceCode.hex(SpaceCode.digest(hub.code()));}
    private void askWrite(Uri tree,String path){
        String group=groupId();
        new AlertDialog.Builder(this).setTitle("Разрешить удаление всем участникам?")
            .setMessage(path+"\n\nУчастники с кодом смогут с любого подключённого устройства удалять файлы из этой папки и её подпапок. Выбранный оригинал удаляется с этого устройства. Другие копии сохраняются. Режим корзины определяет устройство, с которого удаляют. Без корзины удаление происходит сразу, с корзиной — при её очистке.\n\nЧтобы дать доступ, ещё раз выберите эту же папку и подтвердите разрешение Android.")
            .setNegativeButton("Отмена",null)
            .setPositiveButton("Выбрать папку",(dialog,which)->{
                if(!group.equals(groupId())||!hub.trees().contains(tree)){toast("Список папок изменился");return;}
                Intent pick=new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)
                    .addFlags(Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION|Intent.FLAG_GRANT_READ_URI_PERMISSION
                            |Intent.FLAG_GRANT_WRITE_URI_PERMISSION|Intent.FLAG_GRANT_PREFIX_URI_PERMISSION)
                    .putExtra(DocumentsContract.EXTRA_INITIAL_URI,
                            DocumentsContract.buildDocumentUriUsingTree(tree,DocumentsContract.getTreeDocumentId(tree)));
                pendingTree=tree;pendingGroup=group;
                try{startActivityForResult(pick,WRITE_TREE);}
                catch(RuntimeException e){
                    pendingTree=null;pendingGroup=null;toast("Системный выбор папки недоступен");
                }
            }).show();
    }
    private void finishWrite(int result,Intent data){
        Uri expected=pendingTree;
        String group=pendingGroup;
        pendingTree=null;pendingGroup=null;
        if(result!=RESULT_OK)return;
        Uri chosen=data==null?null:data.getData();
        if(!storageTree(expected)||!expected.equals(chosen)){
            toast("Выберите ту же папку. Удаление не разрешено.");return;
        }
        if(!groupId().equals(group)||!hub.trees().contains(expected)){
            toast("Список папок изменился. Удаление не разрешено.");return;
        }
        int flags=Intent.FLAG_GRANT_READ_URI_PERMISSION|Intent.FLAG_GRANT_WRITE_URI_PERMISSION;
        try{
            if((data.getFlags()&flags)!=flags)throw new SecurityException();
            getContentResolver().takePersistableUriPermission(expected,flags);
            refreshGrants();
            if(!writeGrants.contains(expected))throw new SecurityException();
            hub.writable(expected,true);
            if(!hub.writable(expected))throw new SecurityException();
            toast("Удаление из папки разрешено всем участникам");
        }catch(RuntimeException e){
            hub.writable(expected,false);
            toast("Android не разрешил запись. Папка доступна только для чтения.");
        }
        previous="";render();
    }
    private void join(String code){
        hub.change(code);previous="";render();
        if(!code.isEmpty()&&Build.VERSION.SDK_INT>=33&&checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)!=PackageManager.PERMISSION_GRANTED)
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS},103);
    }
    private void confirm(String code){
        if(code.equals(hub.code())){toast("Устройство уже подключено");return;}
        boolean leaving=code.isEmpty();
        String desc=leaving?"Обмен остановится, список чужих файлов и доступ к выбранным папкам на этом устройстве будут очищены. Оригиналы останутся на месте.":
            "Участники с кодом смогут читать общие файлы. Чтобы разрешить им удалять оригиналы, отдельно включите удаление для нужной папки. При смене Пространства доступ к прежним папкам будет закрыт.";
        if(code.contains("/"))desc="Связь через "+new SpaceCode(code).host+". Подключайтесь только к своему серверу.\n\n"+desc;
        new AlertDialog.Builder(this).setTitle(leaving?"Отключить устройство?":"Подключить устройство?")
            .setMessage(desc).setNegativeButton("Отмена",null).setPositiveButton(leaving?"Отключить":"Подключить",(d,w)->{
                if(!hub.code().isEmpty()){hub.pause(true);for(Uri tree:hub.trees())hub.setTree(tree,false);}
                join(code);
            }).show();
    }
    private void scan(){
        if(checkSelfPermission(Manifest.permission.CAMERA)!=PackageManager.PERMISSION_GRANTED)
            requestPermissions(new String[]{Manifest.permission.CAMERA},SCAN);
        else startActivityForResult(new Intent(this,SpaceCamera.class),SCAN);
    }
    public void onRequestPermissionsResult(int req,String[] permissions,int[] grants){
        super.onRequestPermissionsResult(req,permissions,grants);
        if(req==104||req==105){
            Uri uri=req==104?SpaceLibrary.PHOTOS:SpaceLibrary.VIDEOS;
            if(SpaceLibrary.allowed(this,uri)){hub.setTree(uri,true);previous="";render();}
            else toast("Нет доступа к выбранной категории");
            return;
        }
        if(req==SCAN){if(grants.length>0&&grants[0]==PackageManager.PERMISSION_GRANTED)scan();else toast("Можно ввести код вручную");}
    }
    private void input(boolean code){
        EditText e=new EditText(this);e.setSingleLine();e.setTextColor(c[3]);e.setTextSize(17);
        e.setInputType(InputType.TYPE_CLASS_TEXT|(code?InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD:InputType.TYPE_TEXT_FLAG_CAP_SENTENCES));
        e.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        if(!code){e.setText(hub.name());e.selectAll();}
        e.setFilters(new InputFilter[]{new InputFilter.LengthFilter(code?180:48)});
        FrameLayout wrap=new FrameLayout(this);wrap.setPadding(dp(22),dp(12),dp(22),0);wrap.addView(e);
        AlertDialog d=new AlertDialog.Builder(this).setTitle(code?"Код пространства":"Имя устройства").setView(wrap)
            .setNegativeButton("Отмена",null).setPositiveButton("Готово",null).create();
        d.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        d.show();d.getButton(-1).setOnClickListener(v->{
            String value=e.getText().toString().trim();
            if(value.isEmpty())return;
            if(code)try{confirm(new SpaceCode(value).text);}catch(Exception ex){e.setError("Проверьте код");return;}
            else{hub.rename(value);render();}
            d.dismiss();
        });
        e.requestFocus();
    }
    private void showCode(){
        try{
            String code=hub.code();
            BitMatrix qr=new QRCodeWriter().encode("NOTES1:"+code,BarcodeFormat.QR_CODE,600,600);
            int[] p=new int[360000];
            for(int y=0;y<600;y++)for(int x=0;x<600;x++)p[600*y+x]=qr.get(x,y)?Color.BLACK:Color.WHITE;
            LinearLayout content=new LinearLayout(this);content.setOrientation(LinearLayout.VERTICAL);content.setGravity(Gravity.CENTER_HORIZONTAL);
            ImageView image=new ImageView(this);image.setImageBitmap(Bitmap.createBitmap(p,600,600,Bitmap.Config.ARGB_8888));
            int size=Math.min(dp(248),getResources().getDisplayMetrics().widthPixels-dp(88));
            content.addView(image,size,size);
            TextView value=text(code,16,c[3]);value.setTypeface(Typeface.MONOSPACE);value.setGravity(Gravity.CENTER);value.setTextIsSelectable(true);
            content.addView(value);
            TextView info=text("Показывайте код только доверенным участникам. С ним можно читать общие файлы и удалять оригиналы в папках, где вы разрешили удаление.",14,c[4]);
            info.setGravity(Gravity.CENTER);content.addView(info);
            ScrollView scroll=new ScrollView(this);scroll.addView(content);
            AlertDialog d=new AlertDialog.Builder(this).setTitle("Код пространства").setView(scroll).setPositiveButton("Готово",null).create();
            d.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);d.show();
        }catch(Exception e){toast("Не удалось показать код");}
    }
    private void mediaSources(){
        new AlertDialog.Builder(this).setTitle("Открыть доступ для чтения")
            .setItems(new String[]{"К фотографиям","К видеозаписям"},(d,i)->{
                Uri source=i==0?SpaceLibrary.PHOTOS:SpaceLibrary.VIDEOS;
                String permission=SpaceLibrary.permission(source);
                if(checkSelfPermission(permission)==PackageManager.PERMISSION_GRANTED){
                    hub.setTree(source,true);previous="";render();
                }else{
                    String[] list=Build.VERSION.SDK_INT>=34?new String[]{permission,Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED}:new String[]{permission};
                    requestPermissions(list,104+i);
                }
            }).setNegativeButton("Отмена",null).show();
    }
    private void addFolder(){
        Intent i=new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).addFlags(Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION|Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try{startActivityForResult(i,TREE);}catch(Exception e){toast("Выбор папок недоступен. Используйте «Фото и видео устройства».");}
    }
    protected void onActivityResult(int request,int result,Intent data){
        super.onActivityResult(request,result,data);
        if(SpaceRemoval.result(this,request,result))return;
        if(request==WRITE_TREE){if(hub!=null)finishWrite(result,data);return;}
        if(result!=RESULT_OK||data==null)return;
        if(request==SCAN){confirm(data.getStringExtra("code"));return;}
        if(request==TREE&&data.getData()!=null){
            Uri uri=data.getData();
            try{
                if(!DocumentsContract.isTreeUri(uri))throw new SecurityException();
                getContentResolver().takePersistableUriPermission(uri,Intent.FLAG_GRANT_READ_URI_PERMISSION);
                hub.setTree(uri,true);render();
            }catch(RuntimeException e){toast("Не удалось получить доступ. Выберите папку повторно.");}
        }
    }
}
