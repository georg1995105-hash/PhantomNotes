package pro.veor.notes;

import android.content.ContentResolver;
import android.database.ContentObserver;
import android.net.Uri;
import android.os.Handler;
import android.provider.DocumentsContract;
import android.provider.MediaStore;
import java.util.*;

/** Scope folder observation to the visible catalogue, including noisy providers. */
final class SpaceFolderWatch implements AutoCloseable {
    private static final long DEBOUNCE_MS=550L,FOLDER_FALLBACK_MS=12_000L,ALL_FALLBACK_MS=30_000L,ALL_EVENT_MIN_MS=2_500L;
    private final ContentResolver resolver;
    private final SpaceHub hub;
    private final Handler main;
    private final Runnable rescan;
    private boolean visible,allFiles;
    private List<Uri> current=Collections.emptyList();
    private final ContentObserver changes;
    private boolean watching(){return allFiles||!current.isEmpty();}
    private final Runnable fallback=new Runnable(){
        @Override public void run(){
            update();
            if(!visible||!watching())return;
            // Some providers do not announce changes, including documents
            // outside MediaStore. Poll only while the catalogue is visible.
            long interval=allFiles?ALL_FALLBACK_MS:FOLDER_FALLBACK_MS;
            hub.scanVisibleIfDue(interval);
            main.removeCallbacks(this);
            main.postDelayed(this,interval);
        }
    };
    SpaceFolderWatch(ContentResolver resolver,SpaceHub hub,Handler main){
        this.resolver=resolver;this.hub=hub;this.main=main;
        rescan=()->{
            update();
            if(visible&&watching())hub.scanVisibleIfDue(allFiles?ALL_EVENT_MIN_MS:0);
        };
        changes=new ContentObserver(main){
            @Override public void onChange(boolean selfChange){schedule();}
            @Override public void onChange(boolean selfChange,Uri uri){schedule();}
        };
    }
    void start(){if(!visible){visible=true;update();}}
    void update(){
        if(!visible)return;
        List<Uri> effective=hub.visibleTrees(),roots=new ArrayList<>();
        boolean broad=effective.contains(SpaceAuto.ROOT);
        for(Uri tree:effective)if(SpaceLocal.isFolderRoot(tree))roots.add(tree);
        if(allFiles==broad&&current.equals(roots))return;
        boolean broadRemoved=allFiles&&!broad;
        stopWatching();
        current=roots;allFiles=broad;
        if(broadRemoved)hub.scanVisibleIfDue(0); // enforce the existing revocation guard
        if(!watching())return;
        Set<Uri> observe=new LinkedHashSet<>(roots);
        for(Uri root:roots){
            String id=DocumentsContract.getTreeDocumentId(root);
            observe.add(DocumentsContract.buildChildDocumentsUriUsingTree(root,id));
            observe.add(DocumentsContract.buildChildDocumentsUri(root.getAuthority(),id));
        }
        for(Uri uri:observe)try{resolver.registerContentObserver(uri,true,changes);}
        catch(RuntimeException unavailable){}
        try{resolver.registerContentObserver(MediaStore.Files.getContentUri("external"),true,changes);}
        catch(RuntimeException unavailable){}
        main.postDelayed(fallback,allFiles?ALL_FALLBACK_MS:FOLDER_FALLBACK_MS);
    }
    private void schedule(){
        if(!visible||!watching())return;
        main.removeCallbacks(rescan);
        main.postDelayed(rescan,DEBOUNCE_MS);
    }
    private void stopWatching(){
        main.removeCallbacks(rescan);main.removeCallbacks(fallback);
        if(watching())try{resolver.unregisterContentObserver(changes);}
        catch(RuntimeException unavailable){}
        current=Collections.emptyList();allFiles=false;
    }
    @Override public void close(){visible=false;stopWatching();}
}
