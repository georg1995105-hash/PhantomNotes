package pro.veor.notes;

import android.app.*;
import android.content.*;
import android.net.Uri;
import android.os.Bundle;
import android.text.InputFilter;
import android.text.InputType;
import android.view.View;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.widget.*;
import java.io.*;
import java.util.Arrays;
import java.util.Locale;
import java.util.concurrent.*;
import pro.veor.notes.cloudlab.CloudOwnerRecovery;

/** Explicit, local SAF recovery ceremony; the app never shares kits or connects to a provider here. */
public final class SpaceCloudOwnerRecoveryActivity extends EmeraldActivity {
    private static final int EXPORT_KIT=41, EXPORT_ROSTER=42, IMPORT_KIT=43, IMPORT_ROSTER=44;
    private final ExecutorService io=Executors.newSingleThreadExecutor(r->new Thread(r,"NotesOwnerRecovery"));
    private Button make,restore,checkpoint;
    private TextView status;
    private int[] palette;
    private boolean busy;
    private CloudOwnerRecovery.Prepared prepared;
    private SpaceCloudOwnership.OwnerCheckpoint pendingCheckpoint;
    private SpaceCloudConfig.State captured;
    private byte[] kit;

    @Override public void onCreate(Bundle state){
        MainActivity.spaceTheme(this);super.onCreate(state);
        if(SpaceAccess.tv(this)||getSharedPreferences("settings",MODE_PRIVATE).getBoolean("app_lock",false)){finish();return;}
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        palette=MainActivity.spacePalette(this);
        getWindow().setStatusBarColor(palette[0]);getWindow().setNavigationBarColor(palette[0]);
        ScrollView scroll=new ScrollView(this);scroll.setFillViewport(true);scroll.setBackgroundColor(palette[0]);
        LinearLayout body=column();int edge=Math.max(dp(16),(getResources().getDisplayMetrics().widthPixels-dp(520))/2);
        body.setPadding(edge,dp(16),edge,dp(24));scroll.addView(body);setContentView(scroll);
        button(body,"Назад",this::finish);
        TextView header=label("Восстановление владельца",23);header.setAccessibilityHeading(true);body.addView(header);
        body.addView(label("Комплект возвращает право подписывать список доверенных устройств. Он не содержит ключей Bucket.ru и ключа шифрования файлов.",15));
        status=label("",14);status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);body.addView(status);
        make=button(body,"Подготовить комплект для нового архива",this::prepare);
        checkpoint=button(body,"Сохранить подписанный список",this::exportCheckpoint);
        restore=button(body,"Восстановить владельца",this::importKit);
        body.addView(label("Храните комплект и код раздельно. После изменения доверенных устройств обновляйте список и отдельно сохраняйте его номер и отпечаток. Не отправляйте код в чат.",14));
        controls(false,"Настройте профиль облака и поставьте синхронизацию на паузу перед восстановлением.");
    }
    @Override protected void onDestroy(){
        if(prepared!=null)prepared.close();if(kit!=null)Arrays.fill(kit,(byte)0);
        io.shutdown();super.onDestroy();
    }
    private int dp(int value){return Math.round(value*getResources().getDisplayMetrics().density);}
    private LinearLayout column(){LinearLayout box=new LinearLayout(this);box.setOrientation(LinearLayout.VERTICAL);return box;}
    private TextView label(String words,int sp){TextView v=new TextView(this);v.setText(words);v.setTextSize(sp);v.setTextColor(palette[3]);v.setPadding(0,dp(7),0,dp(7));return v;}
    private Button button(LinearLayout parent,String text,Runnable action){
        Button btn=new Button(this);btn.setAllCaps(false);btn.setText(text);btn.setMinHeight(dp(48));btn.setOnClickListener(v->action.run());parent.addView(btn);return btn;
    }
    private void controls(boolean waiting,String text){
        if(isFinishing()||isDestroyed()||status==null)return;
        busy=waiting;status.setText(text);make.setEnabled(!waiting);checkpoint.setEnabled(!waiting);restore.setEnabled(!waiting);
    }
    private interface Step {void run()throws Exception;}
    private void start(Step work,String failure){
        controls(true,"Подождите…");
        try{io.execute(()->{try{work.run();}catch(Exception denied){note(failure);}});}
        catch(RejectedExecutionException closed){controls(false,failure);}
    }
    private void note(String text){runOnUiThread(()->controls(false,text));}
    private void popup(AlertDialog dialog){
        if(isFinishing()||isDestroyed())return;
        if(dialog.getWindow()!=null)dialog.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        dialog.show();
    }
    private SpaceCloudConfig.State activeProfile(){
        SpaceCloudConfig.State state=SpaceCloudConfig.state(this);
        if(!state.hasProfile()||state.enabled||state.expired()){
            controls(false,"Сначала сохраните действующий ключ и поставьте облако на паузу.");return null;
        }
        return state;
    }
    private void prepare(){
        if(busy)return;
        SpaceCloudConfig.State state=activeProfile();if(state==null)return;
        popup(new AlertDialog.Builder(this).setTitle("Комплект для нового архива")
            .setMessage("Только для нового архива, для которого ещё не выпускали приглашений. Старый незарезервированный ключ перенести нельзя.")
            .setNegativeButton("Отмена",null).setPositiveButton("Продолжить",(d,w)->start(()->{
                try(SpaceCloudRuntime.Profile p=SpaceCloudConfig.open(this,state,false)){
                    if(!SpaceCloudOwnership.portableProvisionAllowed(this,p))throw new IOException();
                    CloudOwnerRecovery.Prepared next=CloudOwnerRecovery.provision(p.vaultId,p.bucket);
                    runOnUiThread(()->offerNew(state,next));
                }
            },"Не удалось подготовить комплект. Существующий владелец не заменён.")).create());
    }
    private void offerNew(SpaceCloudConfig.State state,CloudOwnerRecovery.Prepared next){
        if(isFinishing()||isDestroyed()){next.close();return;}
        LinearLayout box=column();box.setPadding(dp(20),dp(8),dp(20),dp(8));
        byte[] raw=next.code();
        TextView code;
        try{code=label("Код восстановления:\n"+CloudOwnerRecovery.codeText(raw),16);}finally{Arrays.fill(raw,(byte)0);}
        code.setTextIsSelectable(true);box.addView(code);
        TextView owner=label("Отпечаток владельца:\n"+next.fingerprint,14);owner.setTextIsSelectable(true);box.addView(owner);
        CheckBox confirmed=new CheckBox(this);confirmed.setText("Я сохранил код и отпечаток отдельно от файла");box.addView(confirmed);
        AlertDialog confirm=new AlertDialog.Builder(this).setTitle("Сохраните код отдельно").setView(box)
            .setNegativeButton("Отмена",null).setPositiveButton("Сохранить файл",null).create();
        confirm.setOnDismissListener(d->{if(prepared!=next){next.close();controls(false,"Комплект не создан.");}});
        popup(confirm);
        confirm.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(false);
        confirmed.setOnCheckedChangeListener((btn,yes)->confirm.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(yes));
        confirm.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->{
            prepared=next;captured=state;confirm.dismiss();openDocument(EXPORT_KIT,"Notes-owner-recovery.norkit");
        });
    }
    private void exportCheckpoint(){
        if(busy)return;
        SpaceCloudConfig.State state=activeProfile();if(state==null)return;
        start(()->{
            try(SpaceCloudRuntime.Profile p=SpaceCloudConfig.open(this,state,false)){
                SpaceCloudOwnership.OwnerCheckpoint next=SpaceCloudOwnership.ownerCheckpoint(this,p);
                runOnUiThread(()->{if(isFinishing()||isDestroyed())return;pendingCheckpoint=next;captured=state;
                    openDocument(EXPORT_ROSTER,"Notes-owner-roster-"+next.epoch+".notesroster");});
            }
        },"Список владельца ещё не готов или действующий ключ недоступен.");
    }
    private void importKit(){
        if(busy)return;
        captured=activeProfile();if(captured==null)return;
        controls(true,"Выберите свой файл комплекта восстановления.");openDocument(IMPORT_KIT,null);
    }
    private void openDocument(int step,String name){
        Intent action=new Intent(name==null?Intent.ACTION_OPEN_DOCUMENT:Intent.ACTION_CREATE_DOCUMENT)
            .addCategory(Intent.CATEGORY_OPENABLE).setType(name==null?"*/*":"application/octet-stream");
        if(name!=null)action.putExtra(Intent.EXTRA_TITLE,name);
        try{startActivityForResult(action,step);}catch(ActivityNotFoundException unavailable){clearPending();controls(false,"Системный выбор файла недоступен.");}
    }
    private void clearPending(){
        if(prepared!=null){prepared.close();prepared=null;}
        if(kit!=null){Arrays.fill(kit,(byte)0);kit=null;}pendingCheckpoint=null;captured=null;
    }
    @Override protected void onActivityResult(int request,int result,Intent data){
        super.onActivityResult(request,result,data);
        if(request<EXPORT_KIT||request>IMPORT_ROSTER)return;
        if(result!=RESULT_OK||data==null||data.getData()==null||captured==null){clearPending();controls(false,"Операция отменена.");return;}
        Uri uri=data.getData();SpaceCloudConfig.State state=captured;
        if(!"content".equals(uri.getScheme())){clearPending();controls(false,"Выберите документ через системное окно.");return;}
        if(request==EXPORT_KIT&&prepared!=null){
            CloudOwnerRecovery.Prepared next=prepared;prepared=null;captured=null;
            start(()->{
                try(CloudOwnerRecovery.Prepared ignored=next;SpaceCloudRuntime.Profile p=SpaceCloudConfig.open(this,state,false)){
                    byte[] sealed=next.kit(),code=next.code();
                    try{
                        writeChecked(uri,sealed,CloudOwnerRecovery.MAX_KIT);
                        try(CloudOwnerRecovery.Opened owner=CloudOwnerRecovery.open(sealed,code,p.vaultId,p.bucket,next.fingerprint)){
                            SpaceCloudOwnership.provisionPortable(this,p,owner);
                        }
                    }finally{Arrays.fill(code,(byte)0);Arrays.fill(sealed,(byte)0);}
                    note("Комплект сохранён и проверен. Теперь можно выдать первое приглашение владельца.");
                }
            },"Владельца не включили. Проверьте, что файл сохранился и открывается через выбранное хранилище.");
        }else if(request==EXPORT_ROSTER&&pendingCheckpoint!=null){
            SpaceCloudOwnership.OwnerCheckpoint ready=pendingCheckpoint;pendingCheckpoint=null;captured=null;
            start(()->{writeChecked(uri,ready.raw,CloudOwnerRecovery.MAX_ROSTER);runOnUiThread(()->showCheckpoint(ready));},"Не удалось сохранить и проверить список.");
        }else if(request==IMPORT_KIT){
            start(()->{byte[] raw=read(uri,CloudOwnerRecovery.MAX_KIT);runOnUiThread(()->{
                if(isFinishing()||isDestroyed()){Arrays.fill(raw,(byte)0);return;}
                kit=raw;openDocument(IMPORT_ROSTER,null);
            });},"Не удалось прочитать комплект восстановления.");
        }else if(request==IMPORT_ROSTER&&kit!=null){
            byte[] raw=kit;kit=null;captured=null;
            start(()->{byte[] signed=read(uri,CloudOwnerRecovery.MAX_ROSTER);runOnUiThread(()->restoreForm(state,raw,signed));},"Не удалось прочитать подписанный список.");
        }else{clearPending();controls(false,"Операция прервана. Начните заново.");}
    }
    private void showCheckpoint(SpaceCloudOwnership.OwnerCheckpoint mark){
        controls(false,"Подписанный список сохранён и проверен.");if(isFinishing()||isDestroyed())return;
        TextView stamp=label("Номер списка: "+mark.epoch+"\nОтпечаток списка:\n"+mark.fingerprint,15);
        stamp.setPadding(dp(20),dp(12),dp(20),dp(12));stamp.setTextIsSelectable(true);
        popup(new AlertDialog.Builder(this).setTitle("Запишите отдельно от файла").setView(stamp).setPositiveButton("Готово",null).create());
    }
    private EditText field(LinearLayout box,String hint,int max,boolean hidden,boolean number){
        EditText text=new EditText(this);text.setSingleLine(true);text.setHint(hint);
        text.setInputType(number?InputType.TYPE_CLASS_NUMBER:InputType.TYPE_CLASS_TEXT|
            (hidden?InputType.TYPE_TEXT_VARIATION_PASSWORD:InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS));
        text.setFilters(new InputFilter[]{new InputFilter.LengthFilter(max)});text.setSaveEnabled(false);text.setSaveFromParentEnabled(false);
        text.setImeOptions(EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING|EditorInfo.IME_FLAG_NO_EXTRACT_UI);
        text.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);box.addView(text,-1,-2);return text;
    }
    private void restoreForm(SpaceCloudConfig.State state,byte[] encrypted,byte[] signed){
        if(isFinishing()||isDestroyed()){Arrays.fill(encrypted,(byte)0);return;}
        LinearLayout box=column();box.setPadding(dp(20),dp(8),dp(20),dp(8));ScrollView page=new ScrollView(this);page.addView(box);
        box.addView(label("Введите значения из своей отдельной записи или с доверенного устройства. Не берите отпечатки из самого файла комплекта.",14));
        EditText code=field(box,"Код восстановления",43,true,false),owner=field(box,"Отпечаток владельца",64,false,false),
            epoch=field(box,"Номер последнего списка",19,false,true),roster=field(box,"Отпечаток последнего списка",64,false,false);
        AlertDialog dialog=new AlertDialog.Builder(this).setTitle("Подтвердите восстановление").setView(page)
            .setNegativeButton("Отмена",null).setPositiveButton("Восстановить",null).create();
        boolean[] launched={false};
        dialog.setOnDismissListener(d->{code.getText().clear();if(!launched[0]){Arrays.fill(encrypted,(byte)0);controls(false,"Восстановление отменено.");}});
        popup(dialog);dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(button->{
            byte[] secret;
            long latest;
            String ownerPin=owner.getText().toString().trim().toLowerCase(Locale.ROOT),rosterPin=roster.getText().toString().trim().toLowerCase(Locale.ROOT);
            try{latest=Long.parseLong(epoch.getText().toString());
                if(latest<1||!ownerPin.matches("[0-9a-f]{64}")||!rosterPin.matches("[0-9a-f]{64}"))throw new IOException();
                secret=CloudOwnerRecovery.parseCode(code.getText().toString());
            }catch(RuntimeException|IOException invalid){code.setError("Проверьте код, номер списка и оба отпечатка");return;}
            launched[0]=true;dialog.dismiss();
            start(()->{
                try(SpaceCloudRuntime.Profile p=SpaceCloudConfig.open(this,state,false);
                    CloudOwnerRecovery.Opened recovered=CloudOwnerRecovery.open(encrypted,secret,p.vaultId,p.bucket,ownerPin)){
                    SpaceCloudOwnership.restorePortable(this,p,recovered,signed,latest,rosterPin);
                    note("Владелец восстановлен. Доступ Bucket.ru и приглашения устройств настраиваются отдельно.");
                }finally{Arrays.fill(secret,(byte)0);Arrays.fill(encrypted,(byte)0);}
            },"Восстановление отклонено: проверьте комплект, профиль и последний подписанный список. Владелец не заменён.");
        });
    }
    private byte[] read(Uri uri,int limit)throws IOException{
        try(InputStream in=getContentResolver().openInputStream(uri);ByteArrayOutputStream data=new ByteArrayOutputStream()){
            if(in==null)throw new IOException();byte[] buffer=new byte[2048];int n;
            while((n=in.read(buffer))!=-1){if(n==0||data.size()+n>limit)throw new IOException();data.write(buffer,0,n);}
            if(data.size()==0)throw new IOException();return data.toByteArray();
        }
    }
    private void writeChecked(Uri uri,byte[] content,int limit)throws IOException{
        try(OutputStream out=getContentResolver().openOutputStream(uri,"wt")){if(out==null)throw new IOException();out.write(content);out.flush();}
        if(!Arrays.equals(read(uri,limit),content))throw new IOException();
    }
}
