package pro.veor.notes.saf.source;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.provider.DocumentsContract;
import android.widget.Button;
import java.io.IOException;

/** Explicit fixture component only; never enumerates or displays the device's real files. */
public final class SyntheticDocumentPicker extends Activity {
    private static final String NOTES_QA_CALLER="pro.veor.notes.saf.client";

    private void reject(String reason){
        setResult(RESULT_CANCELED,new Intent().putExtra("pro.veor.notes.saf.fixture.reject",reason));
        finish();
    }

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        setResult(RESULT_CANCELED);
        Intent request=getIntent();
        if(!NOTES_QA_CALLER.equals(getCallingPackage())){reject("caller");return;}
        if(request==null||!Intent.ACTION_CREATE_DOCUMENT.equals(request.getAction())
                ||!request.hasCategory(Intent.CATEGORY_OPENABLE)
                ||!SyntheticDocuments.TYPE.equals(request.getType())){
            reject("request");
            return;
        }
        String title=request.getStringExtra(Intent.EXTRA_TITLE);
        String id;
        if("qa-empty.bin".equals(title))id="empty";
        else if("qa-existing.bin".equals(title))id="existing";
        else if("qa-revoked.bin".equals(title))id="revoked";
        else if("qa-partial.bin".equals(title))id="partial";
        else if("qa-cancel.bin".equals(title))id=null;
        else{reject("title");return;}
        Button choose=new Button(this);
        choose.setId(R.id.choose_synthetic_document);
        choose.setAllCaps(false);
        String label=id==null?"Cancel synthetic document":"Choose synthetic document";
        choose.setText(label);
        choose.setContentDescription(label);
        choose.setOnClickListener(v->{
            choose.setEnabled(false);
            if(id!=null)try{
                SyntheticDocuments.initialize(this,id);
                Intent selected=new Intent().setData(DocumentsContract.buildDocumentUri(SyntheticDocuments.AUTHORITY,id))
                    .setFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION|Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
                setResult(RESULT_OK,selected);
            }catch(IOException unavailable){setResult(RESULT_CANCELED);}
            finish();
        });
        setContentView(choose);
    }
}
