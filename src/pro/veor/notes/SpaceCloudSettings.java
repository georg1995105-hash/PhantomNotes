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
import android.text.Editable;
import android.text.InputFilter;
import android.text.InputType;
import android.text.method.PasswordTransformationMethod;
import android.util.Base64;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.widget.*;
import java.io.IOException;
import java.math.BigInteger;
import java.security.SecureRandom;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.ResolverStyle;
import java.util.Locale;
import java.util.Arrays;
import java.util.concurrent.*;

/** Device-local cloud grant and explicit storage/cost consent. */
public final class SpaceCloudSettings extends Activity {
    private static final int IMPORT_PROVIDER_EVIDENCE=8343;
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
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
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
        body.addView(label("Bucket.ru · личное хранилище",16,c[3]));
        status=label("",15,c[3]);status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        usage=label("",14,c[4]);body.addView(status);body.addView(usage);
        setup=add("Подключить устройство",this::setup);
        check=add("Проверить подключение",this::check);
        pause=add("",this::pauseOrEnable);
        viewOnly=add("Включить только просмотр",this::enableViewOnly);
        sync=add("Синхронизировать сейчас",this::sync);
        forget=add("Отключить облако",this::forget);
        add("Как создать ключ",this::explainScope);
        add("Доверенные устройства",()->SpaceCloudOwnership.show(this));
        if(SpaceCloudEngine.providerAccepted()&&SpaceCloudEvidence.configured())
            add("Принять проверку провайдера",this::importProviderEvidence);
        add("Оценить общие файлы на устройстве",this::census);
        if(!SpaceCloudEngine.providerAccepted())body.addView(label(
            "Личный архив не будет отправлен: проверка безопасной записи Bucket.ru пока не завершена.",14,c[4]));
        body.addView(label("Без постоянной фоновой службы. Android выбирает время запуска и может ждать сеть, заряд или свободное место. "
            +"После принудительной остановки снова откройте «Заметки». Локальный обмен настраивается отдельно.",14,c[4]));
        render();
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
        usage.setText(!s.hasProfile()?"Вводите отдельный ключ для этого устройства. Личные заметки и вложения не отправляются.":
            s.bucket+" · "+(s.writer?"Защищённая запись":"Только чтение")
            +"\nСрок ключа: "+date(s.expiresAt)
            +(s.checked==0?"":"\nПроверенных копий: "+s.verified
                +"\nОригиналы в каталоге: "+size(s.remoteBytes)
                +(s.retainedBillable>=0?"\nХранение по проверке: "+size(s.retainedBillable):"")
                +(s.writer?"\nДоступно для копирования здесь: "+s.localFiles+" · "+size(s.localBytes):""))
            +(s.enabled?"\n"+(s.unmetered?"Только безлимитные сети":"Разрешена мобильная сеть")
               +(s.viewerOnly?" · без загрузки":""):"")
            +(s.limit>0?"\nЛимит облачных копий: "+size(s.limit):"")
            +(s.pendingTotal>0?"\nПакет: "+s.completed+" из "+s.pendingTotal+" · зарезервировано "+size(s.transferred):""));
        setup.setText(s.hasProfile()?"Заменить ключ этого устройства":"Подключить устройство");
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
        if(s.expired())return "Ключ истёк. Замените его в Bucket.ru и введите новый здесь.";
        switch(s.status){
            case READY: return "Подключение проверено · обмен выключен";
            case SCHEDULED: return "В очереди Android";
            case SYNCING: return SpaceCloudJobs.running(s)?"Синхронизация":"Прервано. Ожидает следующего запуска Android.";
            case DONE: return "Проверка завершена";
            case WAIT: return s.held?"Автоповторы исчерпаны. Нажмите «Повторить сейчас».":"Временный сбой. Следующая попытка с задержкой.";
            case LOW_SPACE: return "Загрузка остановлена: мало места на устройстве";
            case OVER_LIMIT: return "Загрузка остановлена: достигнут лимит облака";
            case BLOCKED: return "Синхронизация остановлена. Проверьте доверенную привязку.";
            case UNAUTHORIZED: return "Bucket.ru отклонил доступ. Проверьте срок и права ключа или замените его.";
            case PAUSED: return "На паузе";
            default:return "Ключ сохранён · подключение не проверено";
        }
    }
    private static String date(long at){
        return at<=0?"не указан":DATE.format(Instant.ofEpochMilli(at).atZone(ZoneId.systemDefault()));
    }
    private static String size(long n){return n<0?"ещё не проверено":SpaceHub.volume(n);}
    private void toast(String message){if(alive)Toast.makeText(this,message,Toast.LENGTH_LONG).show();}
    private void secure(AlertDialog dialog){
        if(dialog.getWindow()!=null)dialog.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        dialog.show();
    }

    private void census(){
        FutureTask<Void> local=new FutureTask<>(()->{
            SpaceCloudRuntime.Plan estimate=SpaceCloudEngine.estimateLocal(SpaceHub.get(this),true);
            ui.post(()->{if(!isFinishing()&&!isDestroyed())new AlertDialog.Builder(this).setTitle("Общие файлы на устройстве")
                .setMessage(estimate.localBytes<0?"Каталог ещё не полный. Проверьте доступ к общим файлам.":
                    estimate.localFiles+" файлов · "+size(estimate.localBytes)+"\nНичего не отправлено. Это объём оригиналов, не счёт Bucket.ru.")
                .setPositiveButton("ОК",null).show();});return null;});
        try{io.execute(local);}catch(RejectedExecutionException busy){toast("Другая проверка ещё не закончилась.");}
    }

    private void explainScope(){
        secure(new AlertDialog.Builder(this).setTitle("Ключ только для этого устройства")
            .setMessage("В Bucket.ru сначала отзовите ранее показанный ключ. Мастер-ключ не используйте. "
                +"Создайте отдельный пользовательский ключ, ограничьте его нужным контейнером и задайте срок. "
                +"Для выгрузки выберите «Защищенная запись», для планшета или ТВ без загрузки — «Только чтение». "
                +"Для отзыва одного устройства удалите только его ключ в Bucket.ru. Ключ S3 и ключ шифрования архива разные: "
                +"замена одного не заменяет другой. Не отправляйте их в чат и не добавляйте в QR локальной группы.")
            .setPositiveButton("Понятно",null).create());
    }
    private LinearLayout fields(){
        LinearLayout wrap=column();wrap.setPadding(dp(16),dp(5),dp(16),dp(7));return wrap;
    }
    private EditText field(LinearLayout box,String title,String hint,int max,int kind,boolean secret){
        TextView name=label(title,14,c[3]);box.addView(name);
        EditText text=new EditText(this);
        text.setId(View.generateViewId());name.setLabelFor(text.getId());
        text.setTextColor(c[3]);text.setHintTextColor(c[4]);text.setHint(hint);
        text.setSingleLine(true);text.setInputType(kind);
        text.setFilters(new InputFilter[]{new InputFilter.LengthFilter(max)});
        text.setSaveEnabled(false);text.setSaveFromParentEnabled(false);
        text.setImeOptions(EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING|EditorInfo.IME_FLAG_NO_EXTRACT_UI);
        text.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        if(secret){text.setTransformationMethod(PasswordTransformationMethod.getInstance());text.setLongClickable(false);}
        box.addView(text,-1,-2);return text;
    }
    private static final int PASSWORD=InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_VARIATION_PASSWORD;
    private void setup(){
        if(SpaceAccess.tv(this)){
            secure(new AlertDialog.Builder(this).setTitle("Привязка ТВ пока недоступна")
                .setMessage("Для облака на ТВ нужен отдельный доступ только на чтение и безопасная привязка с телефона. "
                    +"Ключи не вводятся с пульта и не передаются через обычный QR. Локальный обмен продолжает работать.")
                .setPositiveButton("Понятно",null).create());
            return;
        }
        SpaceCloudConfig.State old=SpaceCloudConfig.state(this);
        LinearLayout box=fields();ScrollView scroll=new ScrollView(this);scroll.addView(box);
        box.addView(label(SpaceCloudRuntime.ENDPOINT+" · "+SpaceCloudRuntime.REGION
            +"\nНовый ключ для этого устройства, без прав на удаление.",14,c[4]));
        EditText bucket=field(box,"Контейнер","Имя приватного контейнера",63,
            InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS,false);
        if(old.hasProfile())bucket.setText(old.bucket);
        EditText id=field(box,"Идентификатор ключа","Access key ID",128,PASSWORD,true);
        EditText secret=field(box,"Секрет ключа","Secret access key",256,PASSWORD,true);
        EditText expires=field(box,"Когда истекает ключ S3","ДД.ММ.ГГГГ ЧЧ:ММ · местное время",16,
            InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS,false);
        EditText recovery=field(box,"Ключ шифрования","43 символа из резервной записи",43,PASSWORD,true);
        CheckBox writer=new CheckBox(this);
        writer.setText("Этот ключ имеет «Защищенную запись»");writer.setTextColor(c[3]);box.addView(writer);
        CheckBox reveal=new CheckBox(this);reveal.setText("Показать ключ шифрования");
        reveal.setTextColor(c[3]);box.addView(reveal);
        reveal.setOnCheckedChangeListener((v,show)->recovery.setTransformationMethod(show?null:PasswordTransformationMethod.getInstance()));
        box.addView(button("Создать ключ для нового архива",()->{
            byte[] generated=new byte[32];new SecureRandom().nextBytes(generated);
            try{
                recovery.setText(Base64.encodeToString(generated,Base64.URL_SAFE|Base64.NO_WRAP|Base64.NO_PADDING));
                reveal.setChecked(true);
                toast("Сохраните ключ шифрования отдельно. Без него восстановление невозможно.");
            }finally{Arrays.fill(generated,(byte)0);}
        }));
        box.addView(label("Для существующего архива введите прежний ключ шифрования, а не новый. "
            +"Включение загрузки будет отдельным шагом.",14,c[4]));
        AlertDialog dialog=new AlertDialog.Builder(this).setTitle("Доступ к облаку").setView(scroll)
            .setNegativeButton("Отмена",null).setPositiveButton("Сохранить",null).create();
        dialog.setOnDismissListener(d->{id.getText().clear();secret.getText().clear();recovery.getText().clear();});
        secure(dialog);dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->{
            byte[] raw=null,seed=null,encoded=null;
            try{
                raw=ascii(secret.getText());encoded=ascii(recovery.getText());
                seed=Base64.decode(encoded,Base64.URL_SAFE|Base64.NO_WRAP|Base64.NO_PADDING);
                byte[] canonical=Base64.encode(seed,Base64.URL_SAFE|Base64.NO_WRAP|Base64.NO_PADDING);
                boolean valid=Arrays.equals(encoded,canonical);Arrays.fill(canonical,(byte)0);
                if(!valid)throw new IllegalArgumentException();
                long cutoff=LocalDateTime.parse(expires.getText().toString().trim(),DATE)
                    .atZone(ZoneId.systemDefault()).toInstant().toEpochMilli();
                if(cutoff<=System.currentTimeMillis()){toast("Укажите будущий срок нового ключа S3.");return;}
                SpaceCloudRuntime.Profile supplied=new SpaceCloudRuntime.Profile(bucket.getText().toString().trim(),
                    id.getText().toString().trim(),raw,seed,writer.isChecked(),true,0,"",cutoff);
                dialog.dismiss();
                local(()->{
                    try(SpaceCloudRuntime.Profile saved=supplied){
                        SpaceCloudConfig.save(this,saved);
                    }
                },"Ключ сохранён только на этом устройстве.");
            }catch(java.time.format.DateTimeParseException invalid){toast("Укажите дату и время: ДД.ММ.ГГГГ ЧЧ:ММ.");}
            catch(RuntimeException invalid){toast("Проверьте контейнер, ключ S3 и ключ шифрования.");}
            finally{
                if(raw!=null)Arrays.fill(raw,(byte)0);if(encoded!=null)Arrays.fill(encoded,(byte)0);
                if(seed!=null)Arrays.fill(seed,(byte)0);
            }
        });
    }
    private static byte[] ascii(Editable text){
        byte[] result=new byte[text.length()];
        for(int i=0;i<text.length();i++){
            char ch=text.charAt(i);
            if(ch<33||ch>126){Arrays.fill(result,(byte)0);throw new IllegalArgumentException();}
            result[i]=(byte)ch;
        }
        return result;
    }

    private void importProviderEvidence(){
        if(!SpaceCloudConfig.state(this).hasProfile()){
            toast("Сначала настройте ключ и доверенное устройство.");return;
        }
        try{
            android.content.Intent pick=new android.content.Intent(android.content.Intent.ACTION_OPEN_DOCUMENT);
            pick.setType("application/octet-stream");pick.addCategory(android.content.Intent.CATEGORY_OPENABLE);
            startActivityForResult(pick,IMPORT_PROVIDER_EVIDENCE);
        }catch(RuntimeException unavailable){toast("Не нашлось приложения для выбора файла.");}
    }
    @Override protected void onActivityResult(int request,int result,android.content.Intent selected){
        super.onActivityResult(request,result,selected);
        if(request!=IMPORT_PROVIDER_EVIDENCE||result!=RESULT_OK||selected==null||selected.getData()==null||
            !SpaceCloudEngine.providerAccepted()||!SpaceCloudEvidence.configured())return;
        android.net.Uri uri=selected.getData();
        if(!"content".equals(uri.getScheme()))return;
        // The user explicitly selected the signed report; this doesn't transfer
        // any files, enroll the device or start its jobs.
        local(()->{
            Context app=getApplicationContext();
            SpaceCloudConfig.State expected=SpaceCloudConfig.state(app);
            try(SpaceCloudRuntime.Profile p=SpaceCloudConfig.open(app,expected,false);
                java.io.InputStream raw=getContentResolver().openInputStream(uri)){
                SpaceCloudEvidence.install(app,p,SpaceCloudOwnership.read(app,p),raw);
            }
        },"Проверка провайдера принята. Сверьте подключение перед включением.");
    }
    private void check(){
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
                SpaceCloudRuntime.Plan plan=SpaceCloudRuntime.backend().inspect(app,profile,stop);
                stop.throwIfCancelled();
                result=SpaceCloudConfig.recordCheck(this,s,plan)?"Проверка чтения пройдена. Ничего не загружено.":
                    "Настройки изменились. Проверьте снова.";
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
        secure(new AlertDialog.Builder(this).setTitle("Открывать только облачные копии?")
            .setMessage("Это устройство не будет загружать оригиналы. Просмотр может расходовать исходящий трафик.")
            .setNegativeButton("Отмена",null).setPositiveButton("Включить просмотр",(d,w)->local(()->{
                if(!SpaceCloudConfig.enableViewer(this,expected,expected.unmetered))throw new IOException();
                SpaceCloudJobs.ensure(this);
            },"Просмотр включён. Загрузка выключена.")).create());
    }
    private void pauseOrEnable(){
        SpaceCloudConfig.State s=SpaceCloudConfig.state(this);
        if(s.enabled){
            if(attempt!=null)attempt.close();
            local(()->{try{SpaceCloudConfig.pause(this);}finally{SpaceCloudJobs.cancel(this);}},"Облако на паузе.");
            return;
        }
        if(!s.confirmed){toast("Сначала проверьте подключение.");return;}
        if(s.writer&&(!s.exact||!s.writeReady)){
            toast("Оценка архива и право на запись не подтверждены. Проверьте подключение ещё раз.");
            return;
        }
        LinearLayout box=fields();ScrollView scroll=new ScrollView(this);scroll.addView(box);
        if(s.writer){
            box.addView(label("Общих файлов на устройстве: "+s.localFiles+" · "+size(s.localBytes)
                +"\nУже тарифицируется: "+size(s.retainedBillable)
                +"\nНовые файлы, метаданные и шифрование: не более "+size(s.additionalCeiling)
                +"\nПроверка расчёта действительна до "+date(s.readyUntil)
                +"\nУже зарезервировано устройством: "+size(s.deviceReserved)
                +"\nТолько разрешённые общие файлы. Ничего из личных заметок.",14,c[3]));
            if(s.retainedBillable>=0&&s.additionalCeiling>=0){
                BigInteger total=BigInteger.valueOf(s.retainedBillable).add(BigInteger.valueOf(s.additionalCeiling));
                BucketCost.Estimate estimate=BucketCost.estimate(total,BigInteger.valueOf(10*SpaceCloudConfig.GIB),24*30);
                box.addView(label("Ориентир за 30 дней: "+estimate.storageRub().toPlainString()+" ₽ за хранение; "
                    +estimate.egressRub().toPlainString()+" ₽ за каждые 10 ГиБ исходящего трафика. "
                    +"Это оценка по последнему замеру, не выписка и не потолок платежа.",
                    14,c[4]));
            }
        }else box.addView(label("Это устройство будет получать каталог и открывать файлы по запросу. Скачивания могут тарифицироваться. Оригиналы с устройства не отправляются.",14,c[3]));
        EditText max=s.writer?field(box,"Лимит этого устройства, ГиБ","Например 30",5,InputType.TYPE_CLASS_NUMBER,false):null;
        if(max!=null){
            if(s.limit>0)max.setText(String.valueOf(s.limit/SpaceCloudConfig.GIB));
            else if(s.allocation>=SpaceCloudConfig.GIB)max.setText(String.valueOf(s.allocation/SpaceCloudConfig.GIB));
            box.addView(label("Устройству выделено: "+size(s.allocation)+". Предел не может превышать эту квоту.",14,c[4]));
        }
        CheckBox wifi=new CheckBox(this);wifi.setText("Только безлимитные сети");wifi.setTextColor(c[3]);
        wifi.setChecked(s.unmetered);box.addView(wifi);
        CheckBox tariff=new CheckBox(this);tariff.setText("Проверил постоянный тариф и доступный баланс");
        tariff.setTextColor(c[3]);if(s.writer)box.addView(tariff);
        CheckBox scope=new CheckBox(this);scope.setText("Нет раскрытых ключей с доступом к этому контейнеру");
        scope.setTextColor(c[3]);if(s.writer)box.addView(scope);
        AlertDialog dialog=new AlertDialog.Builder(this).setTitle(s.writer?"Включить автозагрузку?":"Включить чтение?")
            .setView(scroll).setNegativeButton("Отмена",null).setPositiveButton("Включить",null).create();
        secure(dialog);dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->{
            long budget=0;
            if(s.writer){
                if(!tariff.isChecked()){toast("Сначала проверьте тариф и баланс в Bucket.ru.");return;}
                if(!scope.isChecked()){toast("Сначала уберите доступ раскрытого ключа к этому контейнеру.");return;}
                try{budget=Math.multiplyExact(Long.parseLong(max.getText().toString().trim()),SpaceCloudConfig.GIB);}
                catch(NumberFormatException|ArithmeticException invalid){budget=0;}
                if(budget<=0||budget>SpaceCloudConfig.MAX_LIMIT||budget>s.allocation||budget<s.deviceMinimum){
                    toast("Укажите лимит от "+size(s.deviceMinimum)+" до "+size(s.allocation)+".");return;
                }
            }
            final long limit=budget;
            final boolean unmetered=wifi.isChecked(),checked=tariff.isChecked(),safe=scope.isChecked();
            dialog.dismiss();
            local(()->{
                if(!SpaceCloudConfig.enable(this,s,limit,unmetered,checked,safe))throw new IOException();
                SpaceCloudJobs.ensure(this);
            },"Облако включено. Android запустит синхронизацию, когда позволят условия.");
        });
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
        AlertDialog confirm=new AlertDialog.Builder(this).setTitle("Отключить облако здесь?")
            .setMessage("Удалим сохранённый ключ только с этого устройства и остановим синхронизацию. "
                +"Файлы в Bucket.ru, оригиналы и локальные копии не удаляются. Для отзыва ключа удалите его также в Bucket.ru.")
            .setNegativeButton("Отмена",null).setPositiveButton("Отключить",(d,w)->{
                if(attempt!=null)attempt.close();
                local(()->{try{SpaceCloudConfig.forget(this);}finally{SpaceCloudJobs.cancel(this);}},"Облако отключено на этом устройстве.");
            }).create();
        secure(confirm);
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
