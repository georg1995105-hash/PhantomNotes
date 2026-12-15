package pro.veor.notes;

import android.content.Context;
import android.net.Uri;
import android.provider.DocumentsContract;
import android.provider.MediaStore;
import java.io.IOException;
import java.util.function.BooleanSupplier;

/** Serialize changes on the owning device. Provider calls never hold the hub's UI lock. */
final class SpaceManage {
 private static final int RESTORE=0,TRASH=1,PURGE=2,DELETE=3;
 private static final int DONE=0,DENIED=1,STALE=2,FAILED=3;

 private static boolean readable(Context c,SpaceHub hub,SpaceFile f)throws IOException{
  if(MediaStore.AUTHORITY.equals(f.uri.getAuthority())){
   Uri source=SpaceDelete.mediaSource(f.uri);
   return source!=null&&hub.trees().contains(source)&&SpaceLibrary.allowed(c,source);
  }
  Uri uri=SpaceLocal.document(c.getContentResolver(),f);
  Uri tree=DocumentsContract.buildTreeDocumentUri(uri.getAuthority(),DocumentsContract.getTreeDocumentId(uri));
  return hub.trees().contains(tree);
 }

 static synchronized int apply(Context c,SpaceFile f,int action,String expected,boolean remote,BooleanSupplier valid){
  try{
   SpaceHub hub=SpaceHub.get(c);
   if(action<RESTORE||action>DELETE||!SpaceDelete.local(hub,f))return DENIED;
   boolean fromBin=action==RESTORE||action==PURGE;
   if(expected==null||fromBin==expected.isEmpty())return STALE;
   boolean auto=SpaceAuto.isFile(f.uri);
   if(remote&&!auto&&(!"com.android.externalstorage.documents".equals(f.uri.getAuthority())||
      !DocumentsContract.isTreeUri(f.uri)))return DENIED;
   Uri tree=remote&&!auto?DocumentsContract.buildTreeDocumentUri(f.uri.getAuthority(),
     DocumentsContract.getTreeDocumentId(f.uri)):null;
   class Guard implements BooleanSupplier {
    int status;
    public boolean getAsBoolean(){
     if(Thread.currentThread().isInterrupted()||!valid.getAsBoolean())status=FAILED;
     else if(remote&&!(auto?hub.autoWritable():SpaceDelete.permitted(hub,c.getContentResolver(),tree)))status=DENIED;
     else if(auto&&!SpaceAuto.indexed(hub,f))status=DENIED;
     else if((!auto&&!SpaceDelete.indexed(hub,f))||!expected.equals(hub.stamp(f)))status=STALE;
     else status=DONE;
     return status==DONE;
    }
   }
   Guard guard=new Guard();
   if(!guard.getAsBoolean())return guard.status;
   if(action==RESTORE||action==TRASH){
    if(auto){
     int status=SpaceAuto.manage(c,f,false,guard);
     if(status!=DONE)return status;
    }else if(remote){
     int status=SpaceDelete.inspect(c,f,false);
     if(status!=DONE)return status;
    }else if(!readable(c,hub,f))return DENIED;
    synchronized(hub){
     if(!guard.getAsBoolean())return guard.status;
     hub.mark(f,action==TRASH);
    }
    return DONE;
   }
   int result=auto?SpaceAuto.manage(c,f,true,guard):SpaceDelete.remove(c,f,guard);
   if(guard.status!=DONE)return guard.status;
   if(result==DONE&&action==PURGE){
    // A confirmed deletion stands even if the initiating connection has just closed.
    synchronized(hub){if(expected.equals(hub.stamp(f)))hub.mark(f,false);}
   }
   return result;
  }catch(SecurityException|IOException e){return DENIED;}
  catch(RuntimeException e){return FAILED;}
 }
}
