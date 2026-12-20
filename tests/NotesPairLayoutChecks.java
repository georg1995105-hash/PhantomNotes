package pro.veor.notes;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.graphics.Rect;
import android.os.Bundle;
import android.view.KeyEvent;
import android.view.View;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import android.widget.ListView;
import android.widget.TextView;

import static pro.veor.notes.NotesPairAcceptance.*;

/** Navigation of synthetic notes in the actual Android home and editor views. */
final class NotesPairLayoutChecks {
    private static final String COPY="Копировать текст";

    static void run(NotesPairAcceptance qa,MainActivity home)throws Exception{
        int width=home.getResources().getConfiguration().screenWidthDp;
        float font=home.getResources().getConfiguration().fontScale;
        collapseShared(qa,home,"initial expanded note");

        qa.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_DOWN); // leave touch mode
        focus(qa,homeList(qa,home,"enter D-pad"),TITLE);
        qa.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER);
        await(()->qa.onScreen(BODY),"D-pad center did not open the selected shared note");
        focus(qa,homeList(qa,home,"open D-pad menu"),TITLE);
        copyFromKeyMenu(qa,home);

        collapseShared(qa,home,"after copying via D-pad menu");
        EditText search=qa.ui(()->{
            View action=view(home.getWindow().getDecorView(),View.class,"Поиск заметок");
            need(action!=null&&action.performClick(),"Notes search not reachable");
            EditText field=(EditText)field(home,"search");
            field.setText(TITLE);field.onEditorAction(EditorInfo.IME_ACTION_SEARCH);
            return field;
        });
        // The label also existed on the unfiltered screen. Require the exact current
        // filtered adapter (no local row), an active query, and the matching drawn
        // peer snapshot in the *same* UI call that dispatches the one tap.
        ListView results=homeList(qa,home,"enter exact search filter");
        qa.openShared(home,TITLE,BODY,()->results==field(home,"homeList")&&search.isShown()
                &&TITLE.contentEquals(search.getText())&&TITLE.equals(field(home,"peerQuery"))
                &&results.getCount()==1&&results.getItemAtPosition(0) instanceof SpacePeerNotes.Note);
        qa.ui(()->{
            need(search.isShown()&&TITLE.contentEquals(search.getText()),"Opening the filtered card discarded its search context");
            return null;
        });
        collapseShared(qa,home,"filtered expanded note");
        qa.ui(()->{
            need(search.isShown()&&TITLE.contentEquals(search.getText()),"Back discarded search before closing the shared note");
            return null;
        });
        qa.ui(()->{
            need(home.hasWindowFocus()&&search.isShown()&&field(home,"expandedPeerRow")==null,
                    "Refused second Back because the real collapsed search context was lost");
            return null;
        });
        qa.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK);
        homeList(qa,home,"return from search to Notes");
        qa.awaitUi(()->!search.isShown(),"Second Back did not close the search bar");

        if(width>=840){
            click(qa,homeList(qa,home,"open tablet local editor"),LOCAL);
            ListView sidebar=qa.ui(()->{
                View pane=(View)field(home,"tabletList");
                ListView list=pane==null?null:view(pane,ListView.class,null);
                need(list!=null&&list.isShown(),"Notes editor lost its tablet sidebar");
                return list;
            });
            click(qa,sidebar,TITLE);
            qa.waitForIdleSync();
            qa.ui(()->{
                TextView text=view(sidebar,TextView.class,BODY);
                need(text!=null&&text.isShown()&&text.getGlobalVisibleRect(new Rect()),"Tablet sidebar did not render shared text inline");
                unchangedEditor(home);
                return null;
            });
            qa.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK);
            qa.waitForIdleSync();
            qa.ui(()->{
                need(view(sidebar,TextView.class,BODY)==null,"Back did not collapse the tablet note");
                unchangedEditor(home);
                return null;
            });
            qa.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK);
            await(()->qa.onScreen(TITLE)&&qa.onScreen(LOCAL),"Back did not return to Notes");
        }
        // The pairing fixture next checks preservation of the expanded card off-line.
        qa.openShared(home,TITLE,BODY);
        Bundle evidence=new Bundle();
        evidence.putString("notes_layout",width>=840&&font>=1.25f?"tablet-large-text":width<=400?"phone-compact":"other");
        evidence.putInt("notes_width_dp",width);evidence.putFloat("notes_font_scale",font);
        qa.sendStatus(1,evidence);
    }

    private static void unchangedEditor(MainActivity home)throws Exception{
        EditText editor=(EditText)field(home,"body");
        need(editor!=null&&editor.isShown()&&LOCAL_BODY.contentEquals(editor.getText()),
                "Tablet peer preview closed or changed the existing local editor");
    }
    private static ListView homeList(NotesPairAcceptance qa,MainActivity home,String stage)throws Exception{
        java.util.concurrent.atomic.AtomicReference<ListView> result=new java.util.concurrent.atomic.AtomicReference<>();
        qa.awaitUi(()->{
            need(!home.isFinishing()&&!home.isDestroyed(),"Notes activity was left during "+stage);
            ListView list=(ListView)field(home,"homeList");
            if(list==null||!list.isShown()||!home.hasWindowFocus()||!Integer.valueOf(1).equals(field(home,"tab")))return false;
            result.set(list);return true;
        },"Visible focused Notes list did not return during "+stage);
        return result.get();
    }
    private static void collapseShared(NotesPairAcceptance qa,MainActivity home,String stage)throws Exception{
        homeList(qa,home,"before Back: "+stage);
        qa.ui(()->{
            need(field(home,"expandedPeerRow")!=null&&field(home,"peerMenu")==null,
                    "Refused Back without an actually expanded Notes row: "+stage);
            return null;
        });
        qa.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK);
        homeList(qa,home,"after Back: "+stage);
        qa.awaitUi(()->field(home,"expandedPeerRow")==null,"Back did not collapse actual Notes selection: "+stage);
        await(()->qa.onScreen(TITLE)&&!qa.onScreen(BODY),"Back did not show the current collapsed Notes card: "+stage);
    }
    private static int visibleRow(ListView list,String title){
        for(int i=0;i<list.getChildCount();i++){
            TextView label=view(list.getChildAt(i),TextView.class,title);
            if(label!=null&&label.isShown()&&label.getGlobalVisibleRect(new Rect()))return i;
        }
        return -1;
    }
    private static int row(ListView list,String title){
        int found=visibleRow(list,title);
        need(found>=0,"Expected fixture row not visible: "+title);
        return found;
    }
    private static void focus(NotesPairAcceptance qa,ListView list,String title)throws Exception{
        qa.ui(()->{
            int position=list.getFirstVisiblePosition()+row(list,title);
            need(list.requestFocus(),"Notes list did not accept keyboard focus");
            list.setSelection(position);return null;
        });
        qa.waitForIdleSync();
    }
    private static void click(NotesPairAcceptance qa,ListView list,String title)throws Exception{
        qa.ui(()->{
            int i=row(list,title),position=list.getFirstVisiblePosition()+i;
            need(list.performItemClick(list.getChildAt(i),position,list.getItemIdAtPosition(position)),
                    "Expected fixture row did not respond: "+title);
            return null;
        });
    }
    private static void copyFromKeyMenu(NotesPairAcceptance qa,MainActivity home)throws Exception{
        qa.sendKeyDownUpSync(KeyEvent.KEYCODE_MENU);
        await(()->qa.onScreen(COPY),"Hardware MENU did not expose a copy action");
        // Find the menu option by label rather than its position in the dialog.
        AccessibilityNodeInfo menu=qa.getUiAutomation().getRootInActiveWindow();
        boolean clicked=false;
        if(menu!=null)for(AccessibilityNodeInfo option:menu.findAccessibilityNodeInfosByText(COPY)){
            if(COPY.contentEquals(option.getText()==null?"":option.getText())&&option.isVisibleToUser()
                    &&option.performAction(AccessibilityNodeInfo.ACTION_CLICK)){clicked=true;break;}
            AccessibilityNodeInfo parent=option.getParent();
            if(COPY.contentEquals(option.getText()==null?"":option.getText())&&option.isVisibleToUser()
                    &&parent!=null&&parent.performAction(AccessibilityNodeInfo.ACTION_CLICK)){clicked=true;break;}
        }
        need(clicked,"Copy option was not actionable");
        // A dialog can dismiss before the activity regains window focus; Android gates
        // clipboard reads on foreground window focus.
        qa.awaitUi(home::hasWindowFocus,"Copy menu did not return focus to Notes");
        qa.ui(()->{
            ClipboardManager clipboard=qa.ctx.getSystemService(ClipboardManager.class);
            ClipData value=clipboard==null?null:clipboard.getPrimaryClip();
            need(value!=null&&(TITLE+"\n\n"+BODY).contentEquals(value.getItemAt(0).getText()),
                    "Hardware menu did not copy the full note");
            need(value.getDescription().getExtras()!=null
                    &&value.getDescription().getExtras().getBoolean("android.content.extra.IS_SENSITIVE"),
                    "Hardware menu lost sensitive clipboard indication");
            clipboard.clearPrimaryClip();
            return null;
        });
    }
    private NotesPairLayoutChecks(){}
}
