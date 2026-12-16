package pro.veor.notes;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.net.Network;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.widget.*;
import java.io.IOException;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.ResolverStyle;
import java.util.Locale;
import java.util.concurrent.*;

/** Device-local cloud grant and explicit storage/cost consent. */
public final class SpaceCloudSettings extends Activity {

    private static final DateTimeFormatter DATE=DateTimeFormatter.ofPattern("dd.MM.uuuu HH:mm",Locale.ROOT)
        .withResolverStyle(ResolverStyle.STRICT);
    private final Handler ui=new Handler(Looper.getMainLooper());
    private final ThreadPoolExecutor io=new ThreadPoolExecutor(0,1,6,TimeUnit.SECONDS,
        new ArrayBlockingQueue<>(1),r->new Thread(r,"NotesCloudSettings"));
    private final Runnable redraw=this::render;
    private final SharedPreferences.OnSharedPreferenceChangeListener changes=(p,k)->{
        ui.removeCallbacks(redraw);ui.post(redraw);
    };
    private int[] c;
    private LinearLayout body,firstUse,connection;
    private TextView status,usage,details,connect,setup,other,check,checkAgain,pause,sync,forget,viewOnly,connectionToggle,packageAccess,packageRequest;
    private boolean connectionOpen;
    private android.widget.Switch automatic;
    private SpaceCloudRuntime.Cancel attempt;
    private SpaceCloudJobs.VisibleSync visibleSync;
    private Future<?> pending;
    private Runnable checkDeadline;
    private boolean alive,checking,working;
    private int revision;

    @Override public void onCreate(Bundle saved){
        MainActivity.spaceTheme(this);super.onCreate(saved);
        if(getSharedPreferences("settings",MODE_PRIVATE).getBoolean("app_lock",false)){finish();return;}
        c=MainActivity.spacePalette(this);
        getWindow().setStatusBarColor(c[0]);getWindow().setNavigationBarColor(c[0]);
        if(Color.luminance(c[0])>.5)getWindow().getDecorView().setSystemUiVisibility(8208);
        ScrollView scroll=new ScrollView(this);scroll.setFillViewport(true);scroll.setBackgroundColor(c[0]);
        body=column();
        int edge=Math.max(dp(16),(getResources().getDisplayMetrics().widthPixels-dp(520))/2);
        body.setPadding(edge,dp(9),edge,dp(24));scroll.addView(body);setContentView(scroll);
        LinearLayout row=new LinearLayout(this);row.setGravity(Gravity.CENTER_VERTICAL);
        TextView back=button("‹",this::finish);back.setContentDescription("Назад");
        row.addView(back,dp(48),dp(48));
        TextView title=label("Облако",23,c[3]);title.setTypeface(Typeface.DEFAULT_BOLD);title.setAccessibilityHeading(true);
        row.addView(title,new LinearLayout.LayoutParams(0,-2,1));body.addView(row);
        status=label("",18,c[3]);status.setTypeface(Typeface.DEFAULT_BOLD);
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        usage=label("",14,c[4]);body.addView(status);body.addView(usage);
        firstUse=column();body.addView(firstUse);
        connect=primary(firstUse,"Подключить облако",this::openCardFile);
        setup=secondary(firstUse,"Нет файла? Создать код устройства",this::passport);
        other=secondary(firstUse,"Другой способ подключения",this::cardMenu);
        check=add("Проверить подключение",this::check);
        pause=add("",this::pauseOrEnable);
        viewOnly=add("Включить только просмотр",this::enableViewOnly);
        sync=add("Синхронизировать сейчас",this::sync);
        automatic=new android.widget.Switch(this);
        automatic.setText("Автосинхронизация");automatic.setTextColor(c[3]);automatic.setTextSize(16);
        automatic.setPadding(dp(14),dp(8),dp(14),dp(8));automatic.setMinHeight(dp(48));automatic.setFocusable(true);
        automatic.setOnClickListener(v->toggleAutomatic());body.addView(automatic,new LinearLayout.LayoutParams(-1,-2));
        connectionToggle=add("",()->{connectionOpen=!connectionOpen;render();});
        connection=column();body.addView(connection);
        details=label("",14,c[4]);connection.addView(details);
        add(connection,"Принять новый файл подключения",this::openCardFile);
        packageAccess=secondary(connection,"Принять допуск к общему архиву",this::openPackageFile);
        packageRequest=secondary(connection,"Запросить допуск без нового кода",this::savePackageRequest);
        secondary(connection,"Другой способ подключения",this::cardMenu);
        secondary(connection,"Создать новый код устройства",this::passport);
        checkAgain=add(connection,"Проверить подключение",this::check);
        if(writerAllowed())secondary(connection,"Оценить общие файлы на устройстве",this::census);
        if(!SpaceAccess.tv(this))secondary(connection,"Восстановление владельца",()->{
            if(!working&&!checking)startActivity(new Intent(this,SpaceCloudOwnerRecoveryActivity.class));
        });
        forget=secondary(connection,"Отключить облако",this::forget);
        connectionOpen=saved!=null&&saved.getBoolean("connection-open");
        render();
        if(SpaceAccess.tv(this)){
            TextView target=connect;
            if(SpaceCloudConfig.state(this).hasProfile())
                target=sync.getVisibility()==View.VISIBLE&&sync.isEnabled()?sync:
                    check.getVisibility()==View.VISIBLE&&check.isEnabled()?check:connectionToggle;
            target.post(target::requestFocus);
        }
    }

    @Override protected void onSaveInstanceState(Bundle out){
        super.onSaveInstanceState(out);out.putBoolean("connection-open",connectionOpen);
    }

    @Override protected void onStart(){
        super.onStart();if(c==null)return;
        alive=true;SpaceCloudConfig.listen(this,changes);SpaceCloudJobs.ensure(this);render();
    }
    @Override protected void onStop(){
        alive=false;SpaceCloudConfig.unlisten(this,changes);ui.removeCallbacks(redraw);
        stopVisibleSync();
        if(attempt!=null){attempt.close();attempt=null;}
        if(checkDeadline!=null){ui.removeCallbacks(checkDeadline);checkDeadline=null;}
        if(pending!=null){pending.cancel(true);pending=null;}
        checking=working=false;revision++;
        // Explicit config writes are small, committed transactions. Never stop
        // a scheduled sync just because the user closes the settings screen.
        super.onStop();
    }
    @Override protected void onDestroy(){io.shutdown();super.onDestroy();}

    private int dp(int value){return Math.round(value*getResources().getDisplayMetrics().density);}
    private LinearLayout column(){
        LinearLayout box=new LinearLayout(this);box.setOrientation(LinearLayout.VERTICAL);return box;
    }
    private TextView label(String value,int sp,int color){
        TextView t=new TextView(this);t.setText(value);t.setTextSize(sp);t.setTextColor(color);
        t.setGravity(Gravity.CENTER_VERTICAL);t.setPadding(dp(8),dp(7),dp(8),dp(7));return t;
    }
    private GradientDrawable shape(int color,boolean focused){
        GradientDrawable d=new GradientDrawable();d.setColor(color);d.setCornerRadius(dp(14));
        if(focused)d.setStroke(dp(2),c[2]);return d;
    }
    private TextView button(String value,Runnable action){
        TextView t=label(value,16,c[2]);t.setMinimumHeight(dp(48));t.setFocusable(true);
        t.setPadding(dp(14),dp(8),dp(14),dp(8));
        StateListDrawable background=new StateListDrawable();
        background.addState(new int[]{android.R.attr.state_focused},shape(c[6],true));
        background.addState(new int[]{android.R.attr.state_pressed},shape(c[6],false));
        background.addState(new int[]{},shape(c[1],false));t.setBackground(background);
        t.setOnClickListener(v->action.run());return t;
    }
    private TextView add(String value,Runnable action){return add(body,value,action);}
    private TextView add(LinearLayout parent,String value,Runnable action){
        TextView t=button(value,action);
        LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(-1,-2);
        p.bottomMargin=dp(5);parent.addView(t,p);return t;
    }
    private TextView primary(LinearLayout parent,String value,Runnable action){
        TextView t=add(parent,value,action);
        int words=Color.luminance(c[2])>.179?Color.BLACK:Color.WHITE;
        t.setTextColor(words);t.setTypeface(Typeface.DEFAULT_BOLD);
        // A contrasting focus ring stays visible on TV as well as over a light accent.
        GradientDrawable focus=shape(c[2],false);focus.setStroke(dp(3),words);
        StateListDrawable background=new StateListDrawable();
        background.addState(new int[]{android.R.attr.state_focused},focus);
        background.addState(new int[]{},shape(c[2],false));t.setBackground(background);
        return t;
    }
    private TextView secondary(LinearLayout parent,String value,Runnable action){
        TextView t=add(parent,value,action);
        StateListDrawable background=new StateListDrawable();
        background.addState(new int[]{android.R.attr.state_focused},shape(c[6],true));
        background.addState(new int[]{android.R.attr.state_pressed},shape(c[6],false));
        background.addState(new int[]{},shape(Color.TRANSPARENT,false));t.setBackground(background);
        return t;
    }
    private void enabled(View v,boolean yes){v.setEnabled(yes);v.setAlpha(yes?1:.50f);}
    private void render(){
        if(c==null||isFinishing()||isDestroyed())return;
        SpaceCloudConfig.State s=SpaceCloudConfig.state(this);
        boolean paired=s.hasProfile(),available=!working&&!checking;
        boolean active=SpaceCloudJobs.running(s)||visibleSync!=null&&visibleSync.active(),canCheck=available&&!s.expired()&&!active;
        status.setText(checking?"Проверяем подключение…":working?"Подождите…":paired?stateText(s):"Облако не подключено");
        usage.setText(!paired?"Выберите полученный файл подключения. Пароль и ключи вводить не нужно.":summary(s)+
            (visibleSync!=null&&visibleSync.active()?"\nДля ручной синхронизации оставьте этот экран открытым.":""));
        firstUse.setVisibility(paired?View.GONE:View.VISIBLE);
        enabled(connect,available);enabled(setup,available);enabled(other,available);
        // Keep the needed recovery gesture visible if the first online check is still pending.
        check.setVisibility(paired&&!s.confirmed&&!s.expired()?View.VISIBLE:View.GONE);
        pause.setVisibility(paired&&(s.enabled||s.confirmed&&!s.expired())?View.VISIBLE:View.GONE);
        pause.setText(s.enabled?"Поставить на паузу":s.writer&&s.automatic?"Включить автозагрузку":
            s.writer?"Возобновить обмен":"Включить чтение");
        viewOnly.setVisibility(paired&&s.writer&&s.confirmed&&!s.enabled&&!s.expired()?View.VISIBLE:View.GONE);
        enabled(viewOnly,available);
        sync.setVisibility(s.enabled&&!s.expired()?View.VISIBLE:View.GONE);
        sync.setText(s.held||s.status==SpaceCloudConfig.Status.WAIT?"Повторить сейчас":
            !s.automatic&&s.status==SpaceCloudConfig.Status.SCHEDULED&&s.pendingTotal>s.completed
                ?"Продолжить синхронизацию":"Синхронизировать сейчас");
        automatic.setVisibility(paired?View.VISIBLE:View.GONE);
        automatic.setChecked(s.automatic);
        enabled(automatic,available);
        connectionToggle.setVisibility(paired?View.VISIBLE:View.GONE);
        connectionToggle.setText(connectionOpen?"Свернуть настройки подключения":"Настройки подключения");
        connection.setVisibility(paired&&connectionOpen?View.VISIBLE:View.GONE);
        checkAgain.setVisibility(s.confirmed&&!s.expired()?View.VISIBLE:View.GONE);
        details.setText("Hugging Face · "+s.bucket
            +(s.expiresAt==Long.MAX_VALUE?"":"\nДоступ до "+date(s.expiresAt))
            +(s.enabled?"\n"+(s.unmetered?"Только безлимитные сети":"Разрешена мобильная сеть"):"")
            +(s.limit>0?"\nЛимит облачных копий: "+size(s.limit):"")
            +(s.retainedBillable>=0?"\nХранение по проверке: "+size(s.retainedBillable):"")
            +(s.automatic?"\nАвтоматический обмен запускает Android, когда позволяют условия.":
                "\nБез фоновых задач. Просмотр доступен, синхронизация запускается вручную."));
        enabled(check,canCheck);enabled(checkAgain,canCheck);
        enabled(packageAccess,canCheck);enabled(packageRequest,canCheck);
        packageRequest.setVisibility(!SpaceAccess.tv(this)&&paired&&!s.expired()?View.VISIBLE:View.GONE);
        enabled(pause,!working&&(s.enabled||s.confirmed&&!s.expired()&&!checking));
        enabled(sync,available&&!active&&s.status!=SpaceCloudConfig.Status.OVER_LIMIT);
        enabled(forget,!working);
    }
    private static String summary(SpaceCloudConfig.State s){
        String text=s.writer&&!s.viewerOnly?"Просмотр и загрузка":"Только просмотр";
        if(!s.automatic)text+=" · вручную";
        if(s.localBytes>=0&&s.writer&&!s.viewerOnly)
            text+="\nНа устройстве: "+s.localFiles+" · "+size(s.localBytes);
        if(s.remoteBytes>=0)
            text+="\nПроверено в облаке: "+s.verified+" · "+size(s.remoteBytes);
        if(s.pendingTotal>0)
            text+="\nСинхронизация: "+s.completed+" из "+s.pendingTotal;
        return text;
    }
    private static String stateText(SpaceCloudConfig.State s){
        if(s.expired())return "Срок доступа истёк. Откройте настройки подключения, чтобы заменить карточку.";
        switch(s.status){
            case READY: return "Подключение проверено · обмен выключен";
            case SCHEDULED: return s.automatic?"В очереди Android":"Синхронизация запускается вручную";
            case SYNCING: return SpaceCloudJobs.running(s)?"Синхронизация":s.automatic?
                "Прервано. Ожидает следующего запуска Android.":"Можно запустить синхронизацию вручную.";
            case DONE: return "Проверка завершена";
            case WAIT: return waitText(s.waitReason)+(s.held?" Автоповторы исчерпаны.":"")
                +" Можно нажать «Повторить сейчас».";
            case LOW_SPACE: return "Загрузка остановлена: мало места на устройстве";
            case OVER_LIMIT: return "Загрузка остановлена: достигнут лимит облака";
            case BLOCKED: return s.waitReason==SpaceCloudRuntime.WaitReason.PACKAGE_ACCESS?
                "Общий архив недоступен: нужен действующий допуск. Сохранённые файлы не удалены.":
                "Синхронизация остановлена. Проверьте доверенную привязку.";
            case UNAUTHORIZED: return "Hugging Face отклонил доступ. Проверьте срок и права ключа или замените его.";
            case PAUSED: return "На паузе";
            default:return "Ключ сохранён · подключение не проверено";
        }
    }
    private static String waitText(SpaceCloudRuntime.WaitReason reason){
        switch(reason){
            case NETWORK:return "Потеряно подключение к сети.";
            case SYSTEM:return "Android прервал синхронизацию.";
            case DEADLINE:return "Истекло время одной попытки.";
            case CATALOG:return "Не удалось обновить облачный каталог.";
            case ORIGINALS:return "Не удалось проверить общие файлы на устройстве.";
            case COPY:return "Не удалось завершить копирование.";
            case SOURCE_REVISION:return "Накопитель не сообщает версию файла. Загрузка приостановлена.";
            case PACKAGE_CONFIRMATION:return "Ждём подтверждения предыдущей загрузки. Новый файл пока не отправлен.";
            case SERVER:return "Облачный сервер вернул ошибку.";
            case THROTTLED:return "Облачный сервер ограничил частоту запросов.";
            case TIMEOUT:return "Облачный сервер не ответил вовремя.";
            default:return "Синхронизация прервалась.";
        }
    }
    private static String date(long at){
        return at<=0?"не указан":DATE.format(Instant.ofEpochMilli(at).atZone(ZoneId.systemDefault()));
    }
    private static String size(long n){return n<0?"ещё не проверено":SpaceHub.volume(n);}
    private void toast(String message){if(alive)Toast.makeText(this,message,Toast.LENGTH_LONG).show();}

    private void census(){
        FutureTask<Void> local=new FutureTask<>(()->{
            SpaceCloudRuntime.Plan estimate=SpaceCloudEngine.estimateLocal(SpaceHub.get(this),true);
            ui.post(()->{if(!isFinishing()&&!isDestroyed())new AlertDialog.Builder(this).setTitle("Общие файлы на устройстве")
                .setMessage(estimate.localBytes<0?"Каталог ещё не полный. Проверьте доступ к общим файлам.":
                    estimate.localFiles+" файлов · "+size(estimate.localBytes)+"\nНичего не отправлено. Это объём оригиналов, без служебных данных.")
                .setPositiveButton("ОК",null).show();});return null;});
        try{io.execute(local);}catch(RejectedExecutionException busy){toast("Другая проверка ещё не закончилась.");}
    }

    private LinearLayout fields(){
        LinearLayout wrap=column();wrap.setPadding(dp(16),dp(5),dp(16),dp(7));return wrap;
    }
    private static final int SCAN_CARD=8620,ALLOW_FILES=8621,OPEN_CARD=8622,OPEN_PACKAGES=8623,SAVE_PACKAGE_REQUEST=8624;
    private SpaceCloudConfig.State expectedRequest;
    private android.net.Uri pendingRequest;
    private android.net.Uri pendingUri,pendingPackage;
    private String pendingCard;
    private boolean writerAllowed(){return SpaceCloudBootstrap.writerAllowed(this);}
    private void passport(){
        if(working||checking)return;
        working=true;render();int token=++revision;
        io.execute(()->{
            try{
                String request=SpaceCloudBootstrap.request(getApplicationContext());
                String mark=pro.veor.notes.cloudlab.CloudEnrollment.verifyRequest(request).mark();
                int size=640;
                com.google.zxing.common.BitMatrix qr=new com.google.zxing.qrcode.QRCodeWriter().encode(
                    request,com.google.zxing.BarcodeFormat.QR_CODE,size,size);
                int[] pixels=new int[size*size];
                for(int y=0;y<size;y++)for(int x=0;x<size;x++)pixels[y*size+x]=qr.get(x,y)?Color.BLACK:Color.WHITE;
                android.graphics.Bitmap image=android.graphics.Bitmap.createBitmap(pixels,size,size,android.graphics.Bitmap.Config.ARGB_8888);
                ui.post(()->{
                    if(token!=revision||!alive)return;
                    complete(token,null);
                    LinearLayout box=fields();ScrollView scroll=new ScrollView(this);scroll.addView(box);
                    ImageView preview=new ImageView(this);preview.setImageBitmap(image);
                    preview.setContentDescription("Публичный QR устройства");preview.setAdjustViewBounds(true);
                    box.addView(preview,new LinearLayout.LayoutParams(-1,dp(232)));
                    box.addView(label("Код сверки: "+mark+"\nОтправьте код владельцу облака. Он не даёт доступа к файлам. Полученный файл подключения подойдёт только этому устройству.",14,c[3]));
                    // This QR contains a public request, not the access card or pairing secret.
                    new AlertDialog.Builder(this).setTitle("Код устройства").setView(scroll)
                        .setNegativeButton("Закрыть",null).setPositiveButton("Скопировать",(d,i)->{
                            android.content.ClipboardManager cm=getSystemService(android.content.ClipboardManager.class);
                            if(cm!=null){cm.setPrimaryClip(android.content.ClipData.newPlainText("Код устройства",request));toast("Код скопирован");}
                        }).show();
                });
            }catch(Exception invalid){ui.post(()->complete(token,"Не удалось создать код устройства."));}
        });
    }
    // Only instructions, role and quota may appear here. Never render the sealed card.
    private void cardMenu(){
        if(working||checking)return;
        java.util.List<String> choices=new java.util.ArrayList<>();
        choices.add("Вставить из буфера");
        if(getPackageManager().hasSystemFeature("android.hardware.camera.any"))choices.add("Сканировать QR");
        new AlertDialog.Builder(this).setTitle("Другой способ подключения")
            .setItems(choices.toArray(new String[0]),(d,i)->{if(i==0)pasteCard();else camera();})
            .setNegativeButton("Отмена",null).show();
    }
    private void openCardFile(){
        if(working||checking)return;
        try{
            startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT)
                .setType("*/*").addCategory(Intent.CATEGORY_OPENABLE)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION),OPEN_CARD);
        }catch(RuntimeException missing){
            toast("Не удалось открыть список файлов. Можно вставить карточку из буфера.");
            cardMenu();
        }
    }
    private void openPackageFile(){
        if(working||checking)return;
        try{
            startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT)
                .setType("*/*").addCategory(Intent.CATEGORY_OPENABLE)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION),OPEN_PACKAGES);
        }catch(RuntimeException missing){toast("Не удалось открыть список файлов.");}
    }
    private void savePackageRequest(){
        if(working||checking)return;
        final SpaceCloudConfig.State expected=SpaceCloudConfig.state(this);
        if(!expected.hasProfile()||expected.expired())return;
        new AlertDialog.Builder(this).setTitle("Сохранить запрос допуска?")
            .setMessage("Запрос подтверждает прежнее подключение и не содержит паролей или файлов. В нём есть сведения о подключённых устройствах. Сохраните его только для доверенного владельца. Он действителен 15 минут.")
            .setNegativeButton("Отмена",null).setPositiveButton("Выбрать место",(d,w)->{
                if(!alive||working||checking)return;
                expectedRequest=expected;
                try{
                    startActivityForResult(new Intent(Intent.ACTION_CREATE_DOCUMENT)
                        .setType("application/octet-stream").addCategory(Intent.CATEGORY_OPENABLE)
                        .putExtra(Intent.EXTRA_TITLE,"cloud-access.notesrequest").addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION),
                        SAVE_PACKAGE_REQUEST);
                }catch(RuntimeException missing){expectedRequest=null;toast("Не удалось выбрать место для запроса.");}
            }).show();
    }
    private void writePackageRequest(android.net.Uri where,SpaceCloudConfig.State expected){
        working=true;render();int token=++revision;
        io.execute(()->{
            try{
                byte[] packet=SpaceCloudOwnership.existingPackageRequest(getApplicationContext(),expected);
                if(!expected.generation.equals(SpaceCloudConfig.state(this).generation))throw new IOException();
                try(java.io.OutputStream out=getContentResolver().openOutputStream(where,"wt")){
                    if(out==null)throw new IOException();
                    out.write(packet);
                }
                ui.post(()->complete(token,"Запрос сохранён. Подключение не изменилось."));
            }catch(IOException|RuntimeException invalid){ui.post(()->complete(token,"Запрос не сохранён. Проверьте прежнее подключение."));}
        });
    }
    private void pasteCard(){
        if(working||checking)return;
        android.content.ClipboardManager cm=getSystemService(android.content.ClipboardManager.class);
        android.content.ClipDescription desc=cm==null?null:cm.getPrimaryClipDescription();
        android.content.ClipData clip=desc!=null&&desc.hasMimeType("text/plain")?cm.getPrimaryClip():null;
        CharSequence text=clip!=null&&clip.getItemCount()==1?clip.getItemAt(0).getText():null;
        if(text==null||text.length()>80000){toast("Скопируйте карточку владельца.");return;}
        review(text.toString().trim());
    }
    private void camera(){
        if(checkSelfPermission(android.Manifest.permission.CAMERA)!=android.content.pm.PackageManager.PERMISSION_GRANTED)
            requestPermissions(new String[]{android.Manifest.permission.CAMERA},SCAN_CARD);
        else startActivityForResult(new android.content.Intent(this,SpaceCamera.class).putExtra("cloud-card",true),SCAN_CARD);
    }
    @Override public void onRequestPermissionsResult(int code,String[] names,int[] grants){
        super.onRequestPermissionsResult(code,names,grants);
        if(code==SCAN_CARD&&grants.length==1&&grants[0]==android.content.pm.PackageManager.PERMISSION_GRANTED)camera();
    }
    @Override protected void onActivityResult(int request,int result,android.content.Intent data){
        super.onActivityResult(request,result,data);
        if(request==OPEN_CARD&&result==RESULT_OK&&data!=null&&data.getData()!=null&&"content".equals(data.getData().getScheme()))
            pendingUri=data.getData();
        if(request==OPEN_PACKAGES&&result==RESULT_OK&&data!=null&&data.getData()!=null&&"content".equals(data.getData().getScheme()))
            pendingPackage=data.getData();
        if(request==SAVE_PACKAGE_REQUEST){
            if(result==RESULT_OK&&expectedRequest!=null&&data!=null&&data.getData()!=null&&"content".equals(data.getData().getScheme()))
                pendingRequest=data.getData();
            else expectedRequest=null;
        }
        if(request==SCAN_CARD&&result==RESULT_OK&&data!=null)pendingCard=data.getStringExtra("code");
        if(request==ALLOW_FILES&&!SpaceAuto.allowed(this)){pendingCard=null;toast("Автозагрузка не включена.");}
    }
    @Override protected void onResume(){
        super.onResume();
        if(pendingUri!=null&&c!=null){
            final android.net.Uri source=pendingUri;pendingUri=null;
            working=true;render();int token=++revision;
            io.execute(()->{
                try(java.io.InputStream in=getContentResolver().openInputStream(source)){
                    byte[] data=new byte[80002];int size=0;
                    while(size<data.length){
                        int n=in.read(data,size,data.length-size);if(n<0)break;if(n==0)throw new IOException();size+=n;
                    }
                    if(size>=data.length)throw new IOException();
                    String card=new String(data,0,size,java.nio.charset.StandardCharsets.US_ASCII).trim();
                    ui.post(()->{if(!alive||revision!=token)return;complete(token,null);review(card);});
                }catch(Exception e){ui.post(()->complete(token,"Не удалось открыть карточку."));}
            });
        }
        if(pendingPackage!=null&&c!=null&&!working&&!checking){
            android.net.Uri selected=pendingPackage;pendingPackage=null;reviewPackage(selected);
        }
        if(pendingRequest!=null&&expectedRequest!=null&&c!=null&&!working&&!checking){
            android.net.Uri where=pendingRequest;pendingRequest=null;
            SpaceCloudConfig.State expected=expectedRequest;expectedRequest=null;writePackageRequest(where,expected);
        }
        if(pendingCard!=null&&c!=null){String packet=pendingCard;pendingCard=null;review(packet);}
    }
    private void reviewPackage(android.net.Uri selected){
        final SpaceCloudConfig.State expected=SpaceCloudConfig.state(this);
        if(!expected.hasProfile()||expected.expired())return;
        working=true;render();int token=++revision;
        io.execute(()->{
            try(java.io.InputStream in=getContentResolver().openInputStream(selected)){
                if(in==null)throw new IOException();
                byte[] buffer=new byte[pro.veor.notes.cloudlab.CloudPackageCohort.CAP+1];int at=0;
                while(at<buffer.length){
                    if(Thread.currentThread().isInterrupted())throw new IOException();
                    int n=in.read(buffer,at,buffer.length-at);if(n<0)break;if(n==0)throw new IOException();at+=n;
                }
                if(at==buffer.length)throw new IOException();
                byte[] packet=java.util.Arrays.copyOf(buffer,at);
                SpacePackageEvidence.Preview proof=SpacePackageEvidence.preview(getApplicationContext(),expected,packet);
                ui.post(()->{if(!alive||revision!=token)return;complete(token,null);confirmPackage(expected,packet,proof);});
            }catch(SpacePackageEvidence.LegacyPending pending){
                ui.post(()->complete(token,"Дождитесь завершения текущей синхронизации, затем снова выберите файл допуска."));
            }catch(SpacePackageEvidence.PauseFirst paused){
                ui.post(()->complete(token,"Сначала поставьте текущий обмен на паузу. Затем выберите файл допуска."));
            }catch(IOException|RuntimeException invalid){ui.post(()->complete(token,"Этот допуск не подходит к текущему подключению или истёк."));}
        });
    }
    private void confirmPackage(SpaceCloudConfig.State expected,byte[] packet,SpacePackageEvidence.Preview proof){
        String details=proof.renewal?"Обновится только доступ к общему архиву. Паспорт, согласие и загруженные файлы не изменятся.":
            proof.writer?"Разрешить новую синхронизацию общих файлов с прежним лимитом? Уже сохранённые файлы и привязка устройства останутся.":
                "Разрешить просмотр общего архива? Этот допуск не включает загрузку с устройства.";
        new AlertDialog.Builder(this).setTitle(proof.renewal?"Обновить допуск?":"Принять допуск?")
            .setMessage(details).setNegativeButton("Отмена",null)
            .setPositiveButton(proof.renewal?"Обновить":"Принять",(d,w)->{
                if(!alive||working||checking)return;
                working=true;render();int token=++revision;
                io.execute(()->{
                    try{
                        Context app=getApplicationContext();
                        SpacePackageEvidence.importFromSettings(app,expected,packet,proof);
                        String text;
                        try{
                            SpaceCloudConfig.State now=SpaceCloudConfig.state(app);
                            if(!SpaceCloudConfig.same(app,expected))text="Допуск сохранён, но текущее подключение изменилось.";
                            else{
                                if(proof.renewal&&now.enabled)SpaceCloudJobs.ensure(app);
                                text=now.enabled?"Допуск сохранён. Облако проверится при синхронизации.":
                                    "Допуск сохранён. Синхронизация пока не запущена.";
                            }
                        }catch(RuntimeException unavailable){text="Допуск сохранён. Синхронизацию не удалось поставить в очередь.";}
                        String saved=text;ui.post(()->complete(token,saved));
                    }catch(SpacePackageEvidence.LegacyPending pending){
                        ui.post(()->complete(token,"Текущая синхронизация ещё не завершена. Допуск не применён."));
                    }catch(SpacePackageEvidence.PauseFirst paused){
                        ui.post(()->complete(token,"Поставьте текущий обмен на паузу. Допуск не применён."));
                    }catch(IOException|RuntimeException refused){
                        ui.post(()->complete(token,"Не удалось подтвердить допуск. Проверьте текущее подключение."));
                    }
                });
            }).show();
    }
    private void review(String card){
        if(card==null||!card.startsWith(pro.veor.notes.cloudlab.CloudEnrollment.CARD)){toast("Это не карточка облака.");return;}
        if(working||checking)return;
        working=true;render();int token=++revision;
        io.execute(()->{
            try{
                SpaceCloudBootstrap.Preview preview=SpaceCloudBootstrap.preview(getApplicationContext(),card);
                long budget=preview.allocation;
                ui.post(()->{
                    if(token!=revision||!alive)return;
                    complete(token,null);
                    if(budget>0&&!SpaceAuto.allowed(this)){
                        new AlertDialog.Builder(this).setTitle("Доступ к общим файлам")
                          .setMessage("Для автоматического каталога разрешите доступ к файлам Android. Выбирать папки не нужно. Разрешение само по себе не запускает загрузку.")
                          .setNegativeButton("Отмена",null).setPositiveButton("Разрешить",(d,w)->{
                            pendingCard=card;
                            try{startActivityForResult(new android.content.Intent(android.provider.Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                               android.net.Uri.parse("package:"+getPackageName())),ALLOW_FILES);}
                            catch(RuntimeException e){pendingCard=null;toast("Разрешите доступ к файлам в настройках Android.");}
                          }).show();return;
                    }
                    SpaceCloudConfig.State expected=SpaceCloudConfig.state(this);
                    String message=(expected.hasProfile()?"Текущая привязка будет заменена. ":"")+
                         (preview.expiresAt==Long.MAX_VALUE?"Повторять привязку каждый месяц не нужно. Доступ проверяет Hugging Face. ":
                         "Доступ до "+date(preview.expiresAt)+". ")+
                         "Обмен по локальной сети остановится. Оригиналы останутся на месте. "+
                         (budget>0?"Разрешить зашифрованные копии общих файлов до "+size(budget)+" через безлимитную сеть? При заполнении лимита копирование остановится. Внутренние заметки не отправляются.":
                         "На этом устройстве доступен просмотр. Файлы будут загружаться из облака по запросу.");
                    new AlertDialog.Builder(this).setTitle("Подключить личное облако?").setMessage(message)
                      .setNegativeButton("Отмена",null).setPositiveButton("Подключить",(d,w)->activate(card,expected,budget)).show();
                });
            }catch(Exception e){ui.post(()->complete(token,writerAllowed()?"Карточка истекла, уже использована или выдана другому устройству.":"Нужна действующая карточка просмотра для этого устройства."));}
        });
    }
    private void activate(String card,SpaceCloudConfig.State expected,long budget){
        working=true;render();int token=++revision;
        io.execute(()->{
            try{
                SpaceCloudBootstrap.importCard(getApplicationContext(),card,expected);
                ui.post(()->{if(token!=revision||!alive)return;complete(token,null);check(budget);});
            }catch(Exception e){ui.post(()->complete(token,"Подключение не завершилось. Проверьте доступ к файлам."));}
        });
    }
    private void check(){check(-1);}
    private void check(long enrollmentLimit){
        if(checking||working)return;
        SpaceCloudConfig.State s=SpaceCloudConfig.state(this);
        if(s.expired()){toast("Замените истёкший ключ.");return;}
        Network route=SpaceCloudJobs.activeNetwork(this,false);
        if(!s.hasProfile()||route==null){toast("Подключите интернет и проверьте снова.");return;}
        checking=true;render();int token=++revision;
        SpaceCloudRuntime.Cancel stop=new SpaceCloudRuntime.Cancel(
            ()->SpaceCloudConfig.same(this,s)&&!s.expired()&&SpaceCloudJobs.allowed(this,route,false),ignored->{},route);
        attempt=stop;checkDeadline=stop::close;
        ui.postDelayed(checkDeadline,Math.max(0,Math.min(SpaceCloudJobs.BUDGET,s.expiresAt-System.currentTimeMillis())));
        pending=io.submit(()->{
            String result;
            try(SpaceCloudRuntime.Profile profile=SpaceCloudConfig.open(this,s,false)){
                Context app=getApplicationContext();
                SpaceCloudEngine.bootstrap();SpaceHub.get(app);stop.throwIfCancelled();
                if(profile.writer&&enrollmentLimit>=0)SpaceHub.get(app).writerCensus(stop,TimeUnit.SECONDS.toNanos(25));
                SpaceCloudRuntime.Plan plan=SpaceCloudRuntime.backend().inspect(app,profile,stop);
                stop.throwIfCancelled();
                boolean saved=SpaceCloudConfig.recordCheck(this,s,plan);
                result=saved?"Проверка чтения пройдена. Ничего не загружено.":"Настройки изменились. Проверьте снова.";
                if(saved&&enrollmentLimit>=0){
                    stop.throwIfCancelled();
                    SpaceCloudConfig.State verified=SpaceCloudConfig.state(this);
                    if(!s.generation.equals(verified.generation))throw new IOException();
                    if(profile.writer&&(!plan.canWrite||plan.allocation!=enrollmentLimit)){
                        result="Подключение есть. Загрузка остановлена: проверьте доступ и лимит.";
                    }else if(SpaceCloudConfig.enableEnrolled(app,verified,enrollmentLimit,profile.writer)){
                        SpaceCloudJobs.ensure(app);SpaceCloudJobs.automaticForeground(app,()->{});
                        result=profile.writer?(verified.automatic?"Облако подключено. Включена синхронизация.":
                            "Облако подключено. Синхронизация вручную."):"Облако подключено для просмотра.";
                    }else result="Проверка прошла. Включите обмен в настройках.";
                }
            }catch(SpaceCloudRuntime.Blocked refused){
                SpaceCloudConfig.blocked(this,s,refused.reason);
                result=refused.reason==SpaceCloudRuntime.Blocked.Reason.PACKAGES?
                    "Право доступа к общему архиву не подтверждено. Новый паспорт сейчас не нужен.":
                    "Доступ не подтверждён: проверьте права ключа и доверенную привязку.";
            }catch(IOException|RuntimeException error){result="Подключение не подтверждено. Проверьте ключ, контейнер и связь.";}
            finally{stop.close();}
            String message=result;ui.post(()->complete(token,message));
        });
    }
    private void complete(int token,String message){
        if(!alive||revision!=token)return;
        if(checkDeadline!=null){ui.removeCallbacks(checkDeadline);checkDeadline=null;}
        checking=working=false;pending=null;attempt=null;render();if(message!=null)toast(message);
    }

    private void enableViewOnly(){
        SpaceCloudConfig.State expected=SpaceCloudConfig.state(this);
        if(!expected.confirmed||expected.enabled||expected.expired())return;
        new AlertDialog.Builder(this).setTitle("Открывать только облачные копии?")
            .setMessage("Это устройство не будет загружать оригиналы. Просмотр может расходовать исходящий трафик.")
            .setNegativeButton("Отмена",null).setPositiveButton("Включить просмотр",(d,w)->local(()->{
                if(!SpaceCloudConfig.enableViewer(this,expected,expected.unmetered))throw new IOException();
                SpaceCloudJobs.ensure(this);
            },"Просмотр включён. Загрузка выключена.")).show();
    }
    private void pauseOrEnable(){
        SpaceCloudConfig.State s=SpaceCloudConfig.state(this);
        if(s.enabled){
            stopVisibleSync();
            if(attempt!=null)attempt.close();
            local(()->{try{SpaceCloudConfig.pause(this);}finally{SpaceCloudJobs.cancel(this);}},"Облако на паузе.");
            return;
        }
        if(!s.confirmed){toast("Сначала проверьте подключение.");return;}
        if(s.writer&&!s.pausedWriter()&&(!s.exact||!s.writeReady)){
            toast("Оценка архива и право на запись не подтверждены. Проверьте подключение ещё раз.");
            return;
        }
        LinearLayout box=fields();
        if(s.writer)box.addView(label("Общих файлов: "+s.localFiles+" · "+size(s.localBytes)+"\nЛимит устройства: "+size(s.allocation)
            +"\nАвтоматически создаются зашифрованные копии общих файлов. Оригиналы не удаляются.",14,c[3]));
        else box.addView(label("Каталог обновляется автоматически. Файлы открываются по запросу.",14,c[3]));
        CheckBox wifi=new CheckBox(this);wifi.setText("Только безлимитные сети");wifi.setTextColor(c[3]);
        wifi.setChecked(s.unmetered);box.addView(wifi);
        new AlertDialog.Builder(this).setTitle(s.writer?(s.automatic?"Включить автозагрузку?":"Возобновить обмен вручную?"):
            "Включить чтение?")
            .setView(box).setNegativeButton("Отмена",null).setPositiveButton("Включить",(d,w)->{
                final boolean unmetered=wifi.isChecked();
                local(()->{
                    if(!SpaceCloudConfig.enableEnrolled(this,s,s.writer?s.allocation:0,unmetered))throw new IOException();
                    SpaceCloudJobs.ensure(this);
                },"Облако включено.");
            }).show();
    }
    private void toggleAutomatic(){
        SpaceCloudConfig.State old=SpaceCloudConfig.state(this);
        if(!old.hasProfile()||working||checking){render();return;}
        boolean on=!old.automatic;
        stopVisibleSync();
        local(()->{
            if(!SpaceCloudConfig.setAutomatic(this,old,on))throw new IOException();
        },on?"Автосинхронизация включена.":"Автосинхронизация выключена. Привязка сохранена.");
    }
    private void sync(){
        SpaceCloudConfig.State s=SpaceCloudConfig.state(this);
        if(SpaceCloudJobs.activeNetwork(this,s.unmetered)==null){
            toast(s.unmetered?"Нужна безлимитная сеть.":"Нет связи с интернетом.");return;
        }
        if(s.held){
            local(()->{if(!SpaceCloudConfig.retry(this,s))throw new IOException();},null,this::startSync);
        }else startSync();
    }
    private void startSync(){
        if(!alive||isFinishing()||isDestroyed())return;
        SpaceCloudConfig.State now=SpaceCloudConfig.state(this);
        if(now.automatic){
            if(SpaceCloudJobs.foreground(this,this::render)){SpaceCloudJobs.ensure(this);return;}
        }else if(visibleSync==null||!visibleSync.active()){
            visibleSync=SpaceCloudJobs.visibleSync(this,this::render);
            if(visibleSync!=null){render();return;}
        }
        toast("Синхронизация уже идёт, нет подходящей сети или облако на паузе.");
    }
    private void stopVisibleSync(){
        if(visibleSync!=null){visibleSync.close();visibleSync=null;}
    }
    private void forget(){
        new AlertDialog.Builder(this).setTitle("Отключить облако здесь?")
            .setMessage("Удалим сохранённый ключ только с этого устройства и остановим синхронизацию. "
                +"Файлы в Hugging Face, оригиналы и локальные копии не удаляются. Для отзыва ключа удалите его также в Hugging Face.")
            .setNegativeButton("Отмена",null).setPositiveButton("Отключить",(d,w)->{
                stopVisibleSync();
                if(attempt!=null)attempt.close();
                local(()->{try{SpaceCloudBootstrap.cancel();SpaceCloudConfig.forget(this);}finally{SpaceCloudJobs.cancel(this);}},"Облако отключено на этом устройстве.");
            }).show();
    }
    private interface Command {void run()throws IOException;}
    private void local(Command action,String success){local(action,success,null);}
    private void local(Command action,String success,Runnable then){
        working=true;render();int token=++revision;
        io.execute(()->{
            try{
                action.run();
                ui.post(()->{
                    if(!alive||revision!=token)return;
                    complete(token,success);
                    if(then!=null)then.run();
                });
            }catch(IOException|RuntimeException failure){
                ui.post(()->complete(token,"Настройки не изменены полностью. Проверьте состояние и попробуйте ещё раз."));
            }
        });
    }
}
