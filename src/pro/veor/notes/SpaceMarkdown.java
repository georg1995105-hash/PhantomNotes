package pro.veor.notes;

import android.app.*;
import android.content.*;
import android.net.Uri;
import android.os.Bundle;
import android.provider.DocumentsContract;
import android.view.*;
import android.widget.*;
import java.io.*;
import java.nio.charset.StandardCharsets;

// A new document is written only through the user's explicit system picker.
public final class SpaceMarkdown extends EmeraldActivity {
    private static final int CREATE=7110;
    private EditText name,body;
    private TextView save;
    private boolean writing;
    private int dp(int n){return Math.round(getResources().getDisplayMetrics().density*n);}
    public void onCreate(Bundle b){
        MainActivity.spaceTheme(this);super.onCreate(b);
        int[] c=MainActivity.spacePalette(this);
        LinearLayout root=new LinearLayout(this);root.setOrientation(LinearLayout.VERTICAL);
        int pad=Math.max(dp(16),(getResources().getDisplayMetrics().widthPixels-dp(740))/2);
        root.setPadding(pad,dp(8),pad,dp(10));root.setBackgroundColor(c[0]);
        LinearLayout row=new LinearLayout(this);row.setGravity(Gravity.CENTER_VERTICAL);
        TextView back=new TextView(this);back.setText("Отмена");back.setTextColor(c[2]);back.setTextSize(16);
        back.setOnClickListener(v->onBackPressed());back.setFocusable(true);back.setGravity(Gravity.CENTER_VERTICAL);
        save=new TextView(this);save.setText("Сохранить");save.setTextSize(16);save.setTextColor(c[2]);
        save.setFocusable(true);save.setGravity(Gravity.CENTER_VERTICAL|Gravity.END);
        android.util.TypedValue val=new android.util.TypedValue();
        getTheme().resolveAttribute(android.R.attr.selectableItemBackground,val,true);
        save.setBackgroundResource(val.resourceId);back.setBackgroundResource(val.resourceId);
        row.addView(back,new LinearLayout.LayoutParams(0,dp(50),1));row.addView(save,new LinearLayout.LayoutParams(0,dp(50),1));
        root.addView(row);
        name=new EditText(this);name.setSingleLine(true);name.setHint("Название файла .md");name.setTextSize(19);
        body=new EditText(this);body.setGravity(Gravity.TOP|Gravity.START);body.setHint("Текст Markdown");body.setTextSize(17);
        name.setId(21001);body.setId(21002);
        // Keep the draft well within Android's saved-instance Binder transaction.
        name.setFilters(new android.text.InputFilter[]{new android.text.InputFilter.LengthFilter(160)});
        body.setFilters(new android.text.InputFilter[]{(src,start,end,dest,lo,hi)->{
            if(dest.length()-(hi-lo)+end-start<=180000)return null;
            Toast.makeText(this,"Для нового документа доступно 180 000 символов. Вставьте текст частями в разные файлы.",Toast.LENGTH_LONG).show();
            return dest.subSequence(lo,hi);
        }});
        for(EditText t:new EditText[]{name,body}){t.setTextColor(c[3]);t.setHintTextColor(c[4]);}
        root.addView(name,-1,-2);root.addView(body,new LinearLayout.LayoutParams(-1,0,1));
        save.setOnClickListener(v->pick());setContentView(root);
    }
    public void onConfigurationChanged(android.content.res.Configuration config){
        super.onConfigurationChanged(config);
        View root=((ViewGroup)findViewById(android.R.id.content)).getChildAt(0);
        int pad=Math.max(dp(16),(getResources().getDisplayMetrics().widthPixels-dp(740))/2);
        root.setPadding(pad,dp(8),pad,dp(10));
    }
    private void pick(){
        String s=name.getText().toString().trim();
        if(s.isEmpty())s="Документ";
        if(!s.toLowerCase(java.util.Locale.ROOT).endsWith(".md"))s+=".md";
        Intent i=new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
            .setType("text/markdown").putExtra(Intent.EXTRA_TITLE,SpaceFiles.displayName(s));
        Toast.makeText(this,"Для доступа с других устройств выберите общую папку",Toast.LENGTH_SHORT).show();
        try{startActivityForResult(i,CREATE);}catch(RuntimeException e){fail();}
    }
    private void fail(){
        writing=false;save.setEnabled(true);name.setEnabled(true);body.setEnabled(true);
        Toast.makeText(this,"Документ не сохранён. Проверьте папку и повторите.",Toast.LENGTH_LONG).show();
    }
    public void onBackPressed(){
        if(writing){
            new AlertDialog.Builder(this).setTitle("Сохранение продолжается")
                .setMessage("При выходе дождитесь сообщения о результате перед закрытием приложения.")
                .setNegativeButton("Подождать",null).setPositiveButton("Выйти",(d,w)->finish()).show();
            return;
        }
        if(body.length()==0&&name.length()==0){finish();return;}
        new AlertDialog.Builder(this).setTitle("Закрыть без сохранения?").setNegativeButton("Продолжить",null)
            .setPositiveButton("Закрыть",(d,w)->finish()).show();
    }
    protected void onActivityResult(int request,int result,Intent data){
        super.onActivityResult(request,result,data);
        if(request!=CREATE||result!=RESULT_OK||data==null)return;
        Uri uri=data.getData();
        if(uri==null||!"content".equals(uri.getScheme())||!DocumentsContract.isDocumentUri(this,uri)){fail();return;}
        writing=true;save.setEnabled(false);name.setEnabled(false);body.setEnabled(false);
        String text=body.getText().toString();
        new Thread(()->{
            try(OutputStream out=getContentResolver().openOutputStream(uri,"wt")){
                if(out==null)throw new IOException();
                out.write(text.getBytes(StandardCharsets.UTF_8));
            }catch(Exception e){runOnUiThread(this::fail);return;}
            runOnUiThread(()->{
                SpaceHub.get(this).scan();Toast.makeText(this,"Документ сохранён",Toast.LENGTH_SHORT).show();finish();
            });
        },"Save Markdown").start();
    }
}
