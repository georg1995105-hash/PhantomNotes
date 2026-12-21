package pro.veor.notes;

import android.app.*;
import android.content.*;
import android.net.Uri;
import android.text.InputType;
import android.view.*;
import android.widget.*;
import java.util.Arrays;
import java.io.*;

final class PortableBackupUi {
    static final int EXPORT=46201,IMPORT=46202;
    static void show(Activity a){
        new AlertDialog.Builder(a).setTitle("Резервная копия")
            .setMessage("Можно перенести обычные заметки, ссылки, оформление и вложения без интернета. Скрытые записи останутся скрытыми. Заметки с индивидуальной защитой не включаются. Для открытия файла на другом устройстве понадобится пароль копии.")
            .setNegativeButton("Закрыть",null).setNeutralButton("Восстановить",(d,v)->pick(a,false)).setPositiveButton("Сохранить",(d,v)->pick(a,true)).show();
    }
    private static void pick(Activity a,boolean save){
        Intent i=new Intent(save?Intent.ACTION_CREATE_DOCUMENT:Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType(save?"application/octet-stream":"*/*");
        if(save)i.putExtra(Intent.EXTRA_TITLE,"Заметки-"+new java.text.SimpleDateFormat("yyyy-MM-dd-HHmmss",java.util.Locale.ROOT).format(new java.util.Date())+".pnbackup");
        try{a.startActivityForResult(i,save?EXPORT:IMPORT);}catch(ActivityNotFoundException e){message(a,"В системе нет приложения для выбора файлов.");}
    }
    private static void message(Activity a,String msg){if(!a.isFinishing()&&!a.isDestroyed())new AlertDialog.Builder(a).setTitle("Резервная копия").setMessage(msg).setPositiveButton("OK",null).show();}
    private static EditText pass(Activity a,String hint){EditText e=new EditText(a);e.setSingleLine(true);e.setHint(hint);e.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_VARIATION_PASSWORD|InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);e.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);e.setSaveEnabled(false);return e;}
    private static char[] take(EditText e){char[] b=new char[e.length()];e.getText().getChars(0,b.length,b,0);return b;}
    static void selected(Activity a,Store store,int request,Uri uri){
        if(!"content".equals(uri.getScheme())||uri.getAuthority()==null||uri.getAuthority().startsWith(a.getPackageName())){message(a,"Выберите файл через системное приложение «Файлы».");return;}
        boolean save=request==EXPORT;LinearLayout group=new LinearLayout(a);group.setOrientation(1);int gap=Math.round(a.getResources().getDisplayMetrics().density*20);group.setPadding(gap,0,gap,0);
        EditText first=pass(a,save?"Новый пароль, от 12 символов":"Пароль копии"),second=pass(a,"Повторите пароль");group.addView(first);if(save)group.addView(second);
        AlertDialog ask=new AlertDialog.Builder(a).setTitle(save?"Сохранить резервную копию":"Восстановить копию").setMessage(save?"Запомните пароль файла. Это не PIN устройства.":"Новые записи будут добавлены на это устройство. Существующие записи не заменяются. Изменённый вариант сохраняется отдельно.").setView(group).setNegativeButton("Отмена",null).setPositiveButton(save?"Сохранить":"Восстановить",null).create();
        ask.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        ask.setOnDismissListener(d->{first.setText("");second.setText("");});ask.setOnShowListener(d->ask.getButton(-1).setOnClickListener(v->{
            char[] p=take(first),verify=take(second);
            if(p.length==0||(save&&(p.length<12||!Arrays.equals(p,verify)))){Arrays.fill(p,'\0');Arrays.fill(verify,'\0');first.setError("Проверьте пароль");return;}
            Arrays.fill(verify,'\0');if(!PortableBackup.BUSY.compareAndSet(false,true)){Arrays.fill(p,'\0');message(a,"Другая операция ещё выполняется.");return;}
            ask.dismiss();Toast.makeText(a,save?"Сохранение копии…":"Проверка копии…",Toast.LENGTH_SHORT).show();
            new Thread(()->{
                String msg;File staged=null;
                try{
                    PortableBackup.Result r;
                    if(save){
                        staged=File.createTempFile("notes-encrypted-",".tmp",a.getCacheDir());
                        try(OutputStream out=new FileOutputStream(staged)){r=PortableBackup.write(store,p,out);}
                        try(InputStream src=new FileInputStream(staged);OutputStream out=a.getContentResolver().openOutputStream(uri,"wt")){if(out==null)throw new IOException();byte[] part=new byte[32768];for(int n;(n=src.read(part))!=-1;)out.write(part,0,n);}
                        msg="Сохранено записей: "+r.added+". Не включены защищённые: "+r.excluded+".";
                    }else{
                        try(InputStream src=a.getContentResolver().openInputStream(uri)){if(src==null)throw new IOException();r=PortableBackup.restore(store,p,src);}
                        msg="Добавлено: "+r.added+". Уже были на устройстве: "+r.skipped+".";
                    }
                }catch(PortableBackup.Limit e){msg="Эта копия превышает предел для памяти устройства ("+(PortableBackup.LIMIT>>20)+" МиБ). Операция не завершена.";}
                catch(Exception e){msg=save?"Не удалось записать копию. Сохраняемые заметки не удалены.":"Не удалось восстановить: проверьте пароль и целостность файла. Существующие заметки не изменены.";}
                finally{Arrays.fill(p,'\0');if(staged!=null)staged.delete();PortableBackup.BUSY.set(false);}
                final String result=msg;a.runOnUiThread(()->message(a,result));
            },"notes-portable-file").start();
        }));ask.show();
    }
}
