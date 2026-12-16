package pro.veor.notes;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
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
    private LinearLayout body;
    private TextView status,usage,setup,check,pause,sync,forget,viewOnly;
    private SpaceCloudRuntime.Cancel attempt;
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
        body.addView(label("Пространство · Hugging Face",16,c[3]));
        status=label("",15,c[3]);status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        usage=label("",14,c[4]);body.addView(status);body.addView(usage);
        setup=add("Паспорт устройства",this::passport);
        add("Принять карточку",this::cardMenu);
        check=add("Проверить подключение",this::check);
        pause=add("",this::pauseOrEnable);
        viewOnly=add("Включить только просмотр",this::enableViewOnly);
        sync=add("Синхронизировать сейчас",this::sync);
        forget=add("Отключить облако",this::forget);
        if(writerAllowed())add("Оценить общие файлы на устройстве",this::census);
        else body.addView(label("На Android TV и Android до 11 доступен только просмотр.",14,c[4]));
        body.addView(label("Без постоянной фоновой службы. Android выбирает время запуска и может ждать сеть, заряд или свободное место. "
            +"После принудительной остановки снова откройте «Заметки». Локальный обмен настраивается отдельно.",14,c[4]));
        render();
        if(SpaceAccess.tv(this))setup.post(setup::requestFocus);
    }

    @Override protected void onStart(){
        super.onStart();if(c==null)return;
        alive=true;SpaceCloudConfig.listen(this,changes);SpaceCloudJobs.ensure(this);render();
    }
    @Override protected void onStop(){
        alive=false;SpaceCloudConfig.unlisten(this,changes);ui.removeCallbacks(redraw);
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
    private TextView add(String value,Runnable action){
        TextView t=button(value,action);LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(-1,-2);
        p.bottomMargin=dp(5);body.addView(t,p);return t;
    }
    private void enabled(View v,boolean yes){v.setEnabled(yes);v.setAlpha(yes?1:.50f);}
    private void render(){
        if(c==null||isFinishing()||isDestroyed())return;
        SpaceCloudConfig.State s=SpaceCloudConfig.state(this);
        status.setText(checking?"Проверяем подключение…":s.hasProfile()?stateText(s):"Не подключено");
        usage.setText(!s.hasProfile()?"Создайте паспорт и передайте его владельцу. Затем примите защищённую карточку. Пароль и ключи вводить не нужно.":
            s.bucket+" · "+(s.writer?"Защищённая запись":"Только чтение")
            +(s.expiresAt==Long.MAX_VALUE?"\nДоступ проверяется в Hugging Face":"\nСрок ключа: "+date(s.expiresAt))
            +(s.checked==0?"":"\nПроверенных копий: "+s.verified
                +"\nОригиналы в каталоге: "+size(s.remoteBytes)
                +(s.retainedBillable>=0?"\nХранение по проверке: "+size(s.retainedBillable):"")
                +(s.writer?"\nДоступно для копирования здесь: "+s.localFiles+" · "+size(s.localBytes):""))
            +(s.enabled?"\n"+(s.unmetered?"Только безлимитные сети":"Разрешена мобильная сеть")
               +(s.viewerOnly?" · без загрузки":""):"")
            +(s.limit>0?"\nЛимит облачных копий: "+size(s.limit):"")
            +(s.pendingTotal>0?"\nПакет: "+s.completed+" из "+s.pendingTotal+" · зарезервировано "+size(s.transferred):""));
        setup.setText(s.hasProfile()?"Обновить паспорт":"Создать паспорт");
        check.setVisibility(s.hasProfile()?View.VISIBLE:View.GONE);
        pause.setVisibility(s.hasProfile()?View.VISIBLE:View.GONE);
        pause.setText(s.enabled?"Пауза":s.writer?"Включить автозагрузку":"Включить чтение");
        viewOnly.setVisibility(s.writer&&s.confirmed&&!s.enabled&&!s.expired()?View.VISIBLE:View.GONE);
        enabled(viewOnly,!working&&!checking);
        sync.setVisibility(s.enabled&&!s.expired()?View.VISIBLE:View.GONE);
        sync.setText(s.held||s.status==SpaceCloudConfig.Status.WAIT?"Повторить сейчас":"Синхронизировать сейчас");
        forget.setVisibility(s.hasProfile()?View.VISIBLE:View.GONE);
        enabled(setup,!working&&!checking);
        boolean active=SpaceCloudJobs.running(s);
        enabled(check,!working&&!checking&&!s.expired()&&!active);
        enabled(pause,!working&&(s.enabled||s.confirmed&&!s.expired()&&!checking));
        enabled(sync,!working&&!checking&&!active&&s.status!=SpaceCloudConfig.Status.OVER_LIMIT);
        enabled(forget,!working);
    }
    private static String stateText(SpaceCloudConfig.State s){
        if(s.expired())return "Срок доступа истёк. Обновите паспорт и примите новую карточку.";
        switch(s.status){
            case READY: return "Подключение проверено · обмен выключен";
            case SCHEDULED: return "В очереди Android";
            case SYNCING: return SpaceCloudJobs.running(s)?"Синхронизация":"Прервано. Ожидает следующего запуска Android.";
            case DONE: return "Проверка завершена";
            case WAIT: return s.held?"Автоповторы исчерпаны. Нажмите «Повторить сейчас».":"Временный сбой. Следующая попытка с задержкой.";
            case LOW_SPACE: return "Загрузка остановлена: мало места на устройстве";
            case OVER_LIMIT: return "Загрузка остановлена: достигнут лимит облака";
            case BLOCKED: return "Синхронизация остановлена. Проверьте доверенную привязку.";
            case UNAUTHORIZED: return "Hugging Face отклонил доступ. Проверьте срок и права ключа или замените его.";
            case PAUSED: return "На паузе";
            default:return "Ключ сохранён · подключение не проверено";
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
    private static final int SCAN_CARD=8620,ALLOW_FILES=8621,OPEN_CARD=8622;
    private android.net.Uri pendingUri;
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
                    box.addView(label("Код сверки: "+mark+"\nОтправьте владельцу только этот паспорт. Он не даёт доступа к файлам. Ответная карточка подойдёт только этому устройству.",14,c[3]));
                    // This QR contains a public request, not the access card or pairing secret.
                    new AlertDialog.Builder(this).setTitle("Паспорт устройства").setView(scroll)
                        .setNegativeButton("Закрыть",null).setPositiveButton("Скопировать",(d,i)->{
                            android.content.ClipboardManager cm=getSystemService(android.content.ClipboardManager.class);
                            if(cm!=null){cm.setPrimaryClip(android.content.ClipData.newPlainText("Паспорт устройства",request));toast("Паспорт скопирован");}
                        }).show();
                });
            }catch(Exception invalid){ui.post(()->complete(token,"Не удалось создать защищённый паспорт."));}
        });
    }
    // Only instructions, role and quota may appear here. Never render the sealed card.
    private void cardMenu(){
        if(working||checking)return;
        java.util.List<String> choices=new java.util.ArrayList<>();
        choices.add("Вставить защищённую карточку");
        choices.add("Открыть файл карточки");
        if(getPackageManager().hasSystemFeature("android.hardware.camera.any"))choices.add("Сканировать QR");
        new AlertDialog.Builder(this).setTitle("Карточка от владельца")
             .setItems(choices.toArray(new String[0]),(d,i)->{
                 if(i==2){camera();return;}
                 if(i==1){
                     try{startActivityForResult(new android.content.Intent(android.content.Intent.ACTION_OPEN_DOCUMENT)
                         .setType("*/*").addCategory(android.content.Intent.CATEGORY_OPENABLE)
                         .addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION),OPEN_CARD);}
                     catch(RuntimeException missing){toast("Нет системного приложения для открытия карточки.");}
                     return;
                 }
                 android.content.ClipboardManager cm=getSystemService(android.content.ClipboardManager.class);
                 android.content.ClipDescription desc=cm==null?null:cm.getPrimaryClipDescription();
                 android.content.ClipData clip=desc!=null&&desc.hasMimeType("text/plain")?cm.getPrimaryClip():null;
                 CharSequence text=clip!=null&&clip.getItemCount()==1?clip.getItemAt(0).getText():null;
                 if(text==null||text.length()>80000){toast("Скопируйте карточку владельца.");return;}
                 review(text.toString().trim());
             }).setNegativeButton("Отмена",null).show();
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
        if(pendingCard!=null&&c!=null){String packet=pendingCard;pendingCard=null;review(packet);}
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
            }catch(Exception e){ui.post(()->complete(token,"Привязка прервана. Проверьте разрешения и запросите новый паспорт."));}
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
                        SpaceCloudJobs.ensure(app);SpaceCloudJobs.foreground(app,()->{});
                        result=profile.writer?"Облако подключено. Включена синхронизация.":"Облако подключено для просмотра.";
                    }else result="Проверка прошла. Включите обмен в настройках.";
                }
            }catch(SpaceCloudRuntime.Blocked refused){
                SpaceCloudConfig.blocked(this,s,refused.reason);
                result="Доступ не подтверждён: проверьте права ключа и доверенную привязку.";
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
        new AlertDialog.Builder(this).setTitle(s.writer?"Включить автозагрузку?":"Включить чтение?")
            .setView(box).setNegativeButton("Отмена",null).setPositiveButton("Включить",(d,w)->{
                final boolean unmetered=wifi.isChecked();
                local(()->{
                    if(!SpaceCloudConfig.enableEnrolled(this,s,s.writer?s.allocation:0,unmetered))throw new IOException();
                    SpaceCloudJobs.ensure(this);
                },"Облако включено.");
            }).show();
    }
    private void sync(){
        SpaceCloudConfig.State s=SpaceCloudConfig.state(this);
        if(SpaceCloudJobs.activeNetwork(this,s.unmetered)==null){
            toast(s.unmetered?"Нужна безлимитная сеть.":"Нет связи с интернетом.");return;
        }
        if(s.held){
            local(()->{
                if(!SpaceCloudConfig.retry(this,s))throw new IOException();
                if(!SpaceCloudJobs.foreground(this,this::render))throw new IOException();
                SpaceCloudJobs.ensure(this);
            },"Повтор запущен.");
        }else if(!SpaceCloudJobs.foreground(this,this::render))toast("Синхронизация уже идёт или облако на паузе.");
    }
    private void forget(){
        new AlertDialog.Builder(this).setTitle("Отключить облако здесь?")
            .setMessage("Удалим сохранённый ключ только с этого устройства и остановим синхронизацию. "
                +"Файлы в Hugging Face, оригиналы и локальные копии не удаляются. Для отзыва ключа удалите его также в Hugging Face.")
            .setNegativeButton("Отмена",null).setPositiveButton("Отключить",(d,w)->{
                if(attempt!=null)attempt.close();
                local(()->{try{SpaceCloudBootstrap.cancel();SpaceCloudConfig.forget(this);}finally{SpaceCloudJobs.cancel(this);}},"Облако отключено на этом устройстве.");
            }).show();
    }
    private interface Command {void run()throws IOException;}
    private void local(Command action,String success){
        working=true;render();int token=++revision;
        io.execute(()->{
            String message;
            try{action.run();message=success;}
            catch(IOException|RuntimeException failure){message="Настройки не изменены полностью. Проверьте состояние и попробуйте ещё раз.";}
            String result=message;ui.post(()->complete(token,result));
        });
    }
}
