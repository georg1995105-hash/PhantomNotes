package pro.veor.notes;

import android.app.Activity;
import android.app.AlertDialog;
import android.widget.Toast;

/** Single explicit consent path for a paused trusted pair. Never creates or replaces a pairing. */
final class NotesExchangeResume {
    private NotesExchangeResume() {}
    static void ask(Activity a, boolean switchOn, Runnable redraw){
        if(MainActivity.recoveryBusy()){say(a,"Дождитесь завершения восстановления.");return;}
        SpaceHub hub=SpaceHub.get(a);
        final String group=hub.code();
        final int generation=hub.session();
        final NotesLanInvite approved=NotesLanInvite.savedForRecovery(a);
        if(approved==null && NotesLanInvite.hasSavedBinding(a)){
            say(a,"Не удалось подтвердить сохранённую связь заметок. Привязка и данные не изменены.");return;
        }
        final boolean transfer=approved!=null && approved.owner.equals(NotesRecoveryGuard.prefs(a).getString("id",""));
        new AlertDialog.Builder(a).setTitle("Возобновить обмен?")
            .setMessage(transfer?"Восстановленные обычные заметки будут скопированы на подключённые устройства этого пространства. При удалении на одном устройстве копии на других останутся.":"Удаление заметки не удаляет её копии на других устройствах.")
            .setNegativeButton("Остаться без обмена",null)
            .setPositiveButton("Возобновить",(dialog,which)->{
                synchronized(hub){
                    if(MainActivity.recoveryBusy()||a.isFinishing()||a.isDestroyed())return;
                    NotesLanInvite current=NotesLanInvite.savedForRecovery(a);
                    if(generation!=hub.session()||!group.equals(hub.code())||
                        (approved==null?(current!=null||NotesLanInvite.hasSavedBinding(a)):current==null||!approved.text().equals(current.text()))||
                        (transfer&&!current.owner.equals(NotesRecoveryGuard.prefs(a).getString("id","")))){
                        say(a,"Пространство изменилось. Обмен не возобновлён.");return;
                    }
                    if(transfer){
                        try(Store store=new Store(a)){NoteSyncDb.allowRecovered(store,current.scope());}
                        catch(RuntimeException failure){say(a,"Не удалось подготовить копии. Обмен не возобновлён.");return;}
                    }
                    boolean ok=switchOn?hub.exchange(true,true):NotesRecoveryGuard.continueExchange(a);
                    if(!ok){say(a,"Не удалось сохранить настройку обмена. Привязка сохранена.");return;}
                    if(!switchOn)hub.refresh();
                    if(NoteSync.enabled(a)){SpaceService.ensure(a);NoteSync.resume(a);}
                }
            }).setOnDismissListener(ignored->redraw.run()).show();
    }
    private static void say(Activity a,String msg){Toast.makeText(a,msg,Toast.LENGTH_LONG).show();}
}
