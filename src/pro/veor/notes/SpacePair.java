package pro.veor.notes;

import android.Manifest;
import android.app.*;
import android.content.*;
import android.content.pm.PackageManager;
import android.graphics.*;
import android.net.*;
import android.os.Bundle;
import android.view.*;
import android.widget.*;
import com.google.zxing.BarcodeFormat;
import com.google.zxing.common.BitMatrix;
import com.google.zxing.qrcode.QRCodeWriter;
import java.io.IOException;
import java.net.*;
import java.util.concurrent.*;

public final class SpacePair extends EmeraldActivity {
    private static final int CAMERA=201;
    private static final String MODE="mode";
    static void scan(Activity a){start(a,"scan");}
    static void show(Activity a){start(a,"receive");}
    static void invite(Activity a){start(a,"invite");}
    private static void start(Activity a,String mode){a.startActivity(new Intent(a,SpacePair.class).putExtra(MODE,mode));}
    private final ExecutorService worker=Executors.newSingleThreadExecutor();
    private SpacePairChannel channel;
    private SpaceHub hub;
    private String mode,initial;
    private int[] colors;
    private TextView title,hint;
    private ImageView image;
    private Button close;
    private boolean scanning;
    private int dp(int value){return Math.round(value*getResources().getDisplayMetrics().density);}
    private TextView label(int size,int color){
        TextView t=new TextView(this);
        t.setGravity(Gravity.CENTER);t.setTextColor(color);t.setTextSize(size);return t;
    }
    public void onCreate(Bundle saved){
        MainActivity.spaceTheme(this);super.onCreate(saved);
        if(getSharedPreferences("settings",MODE_PRIVATE).getBoolean("app_lock",false)){finish();return;}
        hub=SpaceHub.get(this);initial=hub.code();mode=getIntent().getStringExtra(MODE);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE|WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        colors=MainActivity.spacePalette(this);
        getWindow().setStatusBarColor(colors[0]);getWindow().setNavigationBarColor(colors[0]);
        LinearLayout root=new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);root.setGravity(Gravity.CENTER);
        root.setBackgroundColor(colors[0]);root.setPadding(dp(20),dp(14),dp(20),dp(12));
        title=label(22,colors[3]);title.setTypeface(Typeface.DEFAULT_BOLD);
        root.addView(title,-1,-2);
        image=new ImageView(this);image.setScaleType(ImageView.ScaleType.FIT_CENTER);
        image.setPadding(0,dp(12),0,dp(12));root.addView(image,new LinearLayout.LayoutParams(-1,0,1));
        hint=label(16,colors[4]);root.addView(hint,-1,-2);
        close=new Button(this);close.setText("Закрыть");close.setOnClickListener(v->finish());
        root.addView(close,-2,-2);setContentView(root);
        if("scan".equals(mode)){
            title.setText("Подключение");
            scanning=true;
            if(saved==null)openCamera();
            else{
                scanning=false;hint.setText("Откройте QR на другом устройстве.");
                close.setText("Сканировать снова");close.setOnClickListener(v->{scanning=true;openCamera();});
            }
        }else if("receive".equals(mode)){
            if(!initial.isEmpty()){finish();return;}
            receive();
        }else if("invite".equals(mode)&&!initial.isEmpty()){
            title.setText("Подключить устройство");
            hint.setText("На втором устройстве откройте «Мои устройства» → «Сканировать QR».\nПоказывайте код только своим устройствам: он даёт доступ к общим файлам группы.");
            try{
    if(new SpaceCode(initial).host.isEmpty()){
     NotesLanInvite invite=NotesLanInvite.prepare(this,initial,hub.self());
     hint.setText("Показывайте QR только своим устройствам. Общие заметки будут сохраняться у них вместе с файлами.");
     if(!NotesLanInvite.accept(this,invite))throw new IOException();
     draw(invite.text());
     Button oldQr=new Button(this);oldQr.setText("QR для старой версии");
     oldQr.setOnClickListener(v->{try{draw("NOTES1:"+initial);hint.setText("Этот код подключает только общий доступ к файлам.");}catch(Exception e){failure("Не удалось создать QR");}});
     root.addView(oldQr,-2,-2);
    }else draw("NOTES1:"+initial);
   }catch(Exception e){failure("Не удалось создать QR");}
        }else finish();
    }
    private void draw(String data)throws Exception{
        int size=640;
        BitMatrix qr=new QRCodeWriter().encode(data,BarcodeFormat.QR_CODE,size,size);
        int[] pixels=new int[size*size];
        for(int y=0;y<size;y++)for(int x=0;x<size;x++)pixels[y*size+x]=qr.get(x,y)?Color.BLACK:Color.WHITE;
        image.setImageBitmap(Bitmap.createBitmap(pixels,size,size,Bitmap.Config.ARGB_8888));
    }
    private void openCamera(){
        if(checkSelfPermission(Manifest.permission.CAMERA)!=PackageManager.PERMISSION_GRANTED)
            requestPermissions(new String[]{Manifest.permission.CAMERA},CAMERA);
        else startActivityForResult(new Intent(this,SpaceCamera.class),CAMERA);
    }
    @Override public void onRequestPermissionsResult(int request,String[] permissions,int[] grants){
        super.onRequestPermissionsResult(request,permissions,grants);
        if(request==CAMERA){
            if(grants.length>0&&grants[0]==PackageManager.PERMISSION_GRANTED)openCamera();
            else{
                scanning=false;hint.setText("Для чтения QR нужен доступ к камере.");
                close.setText("Настройки");
                close.setOnClickListener(v->{
                    try{startActivity(new Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        Uri.parse("package:"+getPackageName())));}catch(RuntimeException ignored){}
                    finish();
                });
            }
        }
    }
    @Override protected void onActivityResult(int request,int result,Intent data){
        super.onActivityResult(request,result,data);
        if(request!=CAMERA)return;
        scanning=false;
        if(result!=RESULT_OK||data==null||!initial.equals(hub.code())){finish();return;}
        String value=data.getStringExtra("code");
        if(SpacePairChannel.isPair(value))send(value);
        else try{
   if(value!=null&&value.startsWith(NotesLanInvite.PREFIX))acceptNotes(NotesLanInvite.parse(value));
   else accept(new SpaceCode(value));
  }catch(RuntimeException e){failure("QR не подходит");}
    }
    private static final class Local {
        final InetAddress ip;
        final int prefix;
        final Network net;
        Local(LinkAddress a,Network n){ip=a.getAddress();prefix=a.getPrefixLength();net=n;}
    }
    @SuppressWarnings("deprecation") private Local network(String qr)throws IOException{
        InetAddress peer=qr==null?null:InetAddress.getByName(qr.split(":")[1]);
        ConnectivityManager manager=getSystemService(ConnectivityManager.class);
        for(Network n:manager.getAllNetworks()){
            NetworkCapabilities caps=manager.getNetworkCapabilities(n);
            if(caps==null||caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
                ||!(caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)||caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)))continue;
            LinkProperties props=manager.getLinkProperties(n);
            if(props!=null)for(LinkAddress a:props.getLinkAddresses()){
                if(a.getAddress() instanceof Inet4Address && a.getAddress().isSiteLocalAddress()){
                    try{SpacePairChannel.checkNetwork(a.getAddress(),a.getPrefixLength(),peer==null?a.getAddress():peer);}
                    catch(IOException unsupported){continue;}
                    return new Local(a,n);
                }
            }
        }
        throw new IOException();
    }
    private boolean current(SpacePairChannel c){return !isFinishing()&&!isDestroyed()&&channel==c&&initial.equals(hub.code());}
    private void receive(){
        title.setText("Подключить с телефона");
        hint.setText("На телефоне откройте «Пространство» → «Мои устройства» → «Сканировать QR».\nОба устройства должны быть в одной домашней сети.");
        SpacePairChannel c=channel=new SpacePairChannel();
        worker.execute(()->{
            try{
                Local n=network(null);
                String qr=c.listen(n.ip,n.prefix);
                runOnUiThread(()->{
                    if(!current(c))return;
                    try{draw(qr);}catch(Exception e){c.close();failure("Не удалось показать QR");}
                });
                SpaceCode code=c.receive();
                runOnUiThread(()->{if(current(c)){image.setImageDrawable(null);hint.setText("");accept(code);}});
            }catch(Exception e){
                runOnUiThread(()->{if(current(c))failure(e instanceof SocketTimeoutException?
                    "Время QR истекло":"Подключите устройства к одной домашней сети");});
            }finally{c.close();}
        });
    }
    private void send(String qr){
        if(!initial.equals(hub.code())||(!initial.isEmpty()&&!hub.enabled())){finish();return;}
        SpaceCode code=new SpaceCode(initial.isEmpty()?SpaceCode.fresh():initial);
        hint.setText("Подключаем…");
        SpacePairChannel c=channel=new SpacePairChannel();
        worker.execute(()->{
            try{
                Local n=network(qr);
                c.send(qr,n.ip,n.prefix,code,n.net::bindSocket);
                runOnUiThread(()->{
                    if(!current(c))return;
                    if(initial.isEmpty())hub.change(code.text);

                    finish();
                });
            }catch(Exception e){
                runOnUiThread(()->{if(current(c))failure("Проверьте общую сеть Wi-Fi и откройте QR заново");});
            }finally{c.close();}
        });
    }
 private void acceptNotes(NotesLanInvite invite){
  NotesLanInvite prior=NotesLanInvite.current(this);
  if(prior!=null&&!prior.text().equals(invite.text())){
   failure("Устройство уже синхронизирует заметки с другим пространством.");
   return;
  }
  boolean same=invite.group.text.equals(initial);
  if(same&&prior!=null){Toast.makeText(this,"Уже подключено",Toast.LENGTH_SHORT).show();finish();return;}
  if(!same&&!initial.isEmpty()){
   failure("Этот QR относится к другому пространству. Текущие заметки и настройки не изменены.");
   return;
  }
  new AlertDialog.Builder(this).setTitle("Подключить своё устройство?")
   .setMessage("В этой домашней сети заметки, ссылки и вложения будут автоматически сохраняться на подключённых устройствах. Доверенные участники смогут их менять и удалять. Личные PIN-коды не передаются.")
   .setPositiveButton("Подключить",(d,w)->{
    if(initial.equals(hub.code())){
     if(!same)hub.change(invite.group.text);
     if(NotesLanInvite.accept(this,invite))Toast.makeText(this,"Устройство подключено",Toast.LENGTH_SHORT).show();
     else Toast.makeText(this,"Не удалось включить обмен заметками",Toast.LENGTH_LONG).show();
    }
    finish();
   }).setNegativeButton("Отмена",(d,w)->finish()).setOnCancelListener(d->finish()).show();
 }
    private void accept(SpaceCode code){
        if(code.text.equals(initial)){Toast.makeText(this,"Уже подключено",Toast.LENGTH_SHORT).show();finish();return;}
        String host=code.host.isEmpty()?"Домашняя сеть":"Сервер "+code.host;
        String note=initial.isEmpty()?"Участники смогут читать общие файлы этого устройства.":"Обмен с прежней группой прекратится. Её зашифрованные копии на этом устройстве будут удалены. Оригиналы на других устройствах не изменятся.";
        new AlertDialog.Builder(this).setTitle(initial.isEmpty()?"Подключить устройство?":"Сменить пространство?")
            .setMessage(host+"\n"+note)
            .setPositiveButton("Подключить",(dialog,w)->{
                if(initial.equals(hub.code())){
                    if(!initial.isEmpty())disconnect(hub);
                    hub.change(code.text);
                    Toast.makeText(this,"Устройство подключено",Toast.LENGTH_SHORT).show();
                }
                finish();
            }).setNegativeButton("Отмена",(d,w)->finish()).setOnCancelListener(d->finish()).show();
    }
    static void disconnect(SpaceHub hub){
        hub.pause(true);hub.clearManual();hub.automatic(false);hub.change("");
        hub.prefs.edit().remove("auto-offered").apply();
    }
    private void failure(String message){
        image.setImageDrawable(null);hint.setText(message);
        if("receive".equals(mode)){
            close.setText("Повторить");close.setOnClickListener(v->{close.setText("Закрыть");close.setOnClickListener(b->finish());receive();});
        }
    }
    @Override protected void onStop(){
        super.onStop();
        if(!scanning&&channel!=null){channel.close();channel=null;finish();}
    }
    @Override protected void onDestroy(){
        if(channel!=null)channel.close();
        worker.shutdownNow();super.onDestroy();
    }
}
