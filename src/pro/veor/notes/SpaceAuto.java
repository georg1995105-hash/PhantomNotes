package pro.veor.notes;

import android.content.Context;
import android.net.Uri;
import android.os.Environment;
import android.os.Build;
import android.os.storage.StorageManager;
import android.os.storage.StorageVolume;
import java.io.EOFException;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.SeekableByteChannel;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributeView;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

/** Direct access only to mounted shared volumes. Private URIs never leave the local catalogue. */
final class SpaceAuto {
 static final Uri ROOT=Uri.parse("space:auto");
 private static final String SCHEME="space-auto";
 private static volatile boolean truncated;

 static boolean allowed(Context c){
  try{
   if(Build.VERSION.SDK_INT>=30)return Environment.isExternalStorageManager();
   return (Build.VERSION.SDK_INT<29||Environment.isExternalStorageLegacy())&&
    c.checkSelfPermission(android.Manifest.permission.READ_EXTERNAL_STORAGE)==android.content.pm.PackageManager.PERMISSION_GRANTED;
  }
  catch(RuntimeException e){return false;}
 }
 static boolean isSource(Uri uri){return ROOT.equals(uri);}
 static boolean isFile(Uri uri){return uri!=null&&SCHEME.equals(uri.getScheme());}
 static boolean truncated(){return truncated;}
 private static volatile boolean cloudIncomplete=true;
 static boolean cloudCensusComplete(){return !cloudIncomplete&&!truncated;}

 // Android 9/10 do not expose StorageVolume.getDirectory(). Bind only mounted public
 // roots returned by Android; never infer a raw /storage path from an arbitrary UUID.
 private static java.io.File legacyRoot(Context c,StorageManager manager,StorageVolume volume){
  if(volume.isPrimary())return Environment.getExternalStorageDirectory();
  if(volume.getUuid()==null)return null;
  for(java.io.File dir:c.getExternalFilesDirs(null)){
   if(dir==null)continue;
   Path p=dir.toPath();
   if(!p.endsWith(Paths.get("Android","data",c.getPackageName(),"files"))||p.getNameCount()<=4)continue;
   java.io.File root=p.getParent().getParent().getParent().getParent().toFile();
   StorageVolume actual=manager.getStorageVolume(root);
   if(actual!=null&&!actual.isPrimary()&&volume.getUuid().equals(actual.getUuid()))return root;
  }
  return null;
 }
 private static Map<String,Path> volumes(Context c){
  Map<String,Path> result=new LinkedHashMap<>();
  StorageManager manager=c.getSystemService(StorageManager.class);
  if(manager==null||!allowed(c))return result;
  for(StorageVolume v:manager.getStorageVolumes()){
   String state=v.getState();
   if(!Environment.MEDIA_MOUNTED.equals(state)&&!Environment.MEDIA_MOUNTED_READ_ONLY.equals(state))continue;
   String id=v.isPrimary()?"primary":Build.VERSION.SDK_INT>=30?v.getMediaStoreVolumeName():v.getUuid();
   if(id==null)id=v.getUuid();
   java.io.File root=Build.VERSION.SDK_INT>=30?v.getDirectory():legacyRoot(c,manager,v);
   if(root==null)continue;
   if(id==null||id.isEmpty())id=root.getName(); // Some USB volumes have no filesystem UUID.
   if(id.isEmpty()||id.contains(":"))continue;
   try{
    if(root.isAbsolute()&&root.getCanonicalFile().equals(root)&&root.isDirectory())
     result.put(id.toLowerCase(Locale.ROOT),root.toPath());
   }catch(IOException|SecurityException ignored){}
  }
  return result;
 }
 private static Set<String> exclusions(SpaceHub hub){
  return hub.prefs.getStringSet("auto-hidden",Collections.emptySet());
 }
 private static boolean visible(String part){
  if(part.isEmpty()||part.startsWith(".")||part.indexOf('\\')>=0)return false;
  String s=part.toLowerCase(Locale.ROOT);
  if(s.startsWith("notes-space-private")&&(s.endsWith(".png")||s.endsWith(".txt")))return false;
  switch(s){
   case "android":case "lost.dir":case "lost+found":case "$recycle.bin":
   case "system volume information":case "__macosx":case "desktop.ini":case "thumbs.db":return false;
   default:return true;
  }
 }
 private static boolean folder(Path dir){
  return visible(dir.getFileName().toString())&&Files.notExists(dir.resolve(".nomedia"),LinkOption.NOFOLLOW_LINKS);
 }
 static Set<String> folders(Context c){
  Set<String> names=new TreeSet<>();
  Map<String,Path> mounted;
  try{mounted=volumes(c);}
  catch(RuntimeException e){return names;}
  for(Path root:mounted.values()){
   try(DirectoryStream<Path> entries=Files.newDirectoryStream(root)){
    for(Path dir:entries)if(Files.isDirectory(dir,LinkOption.NOFOLLOW_LINKS)&&folder(dir))
     names.add(dir.getFileName().toString());
   }catch(IOException|SecurityException|DirectoryIteratorException ignored){}
  }
  return allowed(c)?names:Collections.emptySet();
 }

 // Keep the legacy prefix for the bin, but bind remote requests to this version of the file.
 private static String identity(MessageDigest hash,Uri uri,String name,long size,long date,String mime){
  String stable=SpaceLocal.storageIdentity(hash,uri.getSchemeSpecificPart(),name,size,date,mime);
  return stable+"_"+SpaceCode.hex(hash.digest(SpaceCode.utf(uri.toString()))).substring(0,24);
 }
 private static Uri uri(String key,BasicFileAttributes attr){
  return Uri.fromParts(SCHEME,key,attr.fileKey()+":"+attr.lastModifiedTime().to(TimeUnit.NANOSECONDS));
 }
 static List<SpaceFile> scan(Context c,String self,MessageDigest hash)throws IOException{
  cloudIncomplete=true; // Never publish against an interrupted/pending scan.
  if(!allowed(c))throw new IOException("Storage access revoked");
  Set<String> excluded=exclusions(SpaceHub.get(c));
  List<SpaceFile> list=new ArrayList<>();
  class Walker extends SimpleFileVisitor<Path> {
   Path root;
   String volume;
   int chars;
   boolean full,unavailable;
   @Override public FileVisitResult preVisitDirectory(Path dir,BasicFileAttributes attrs)throws IOException{
    SpaceLocal.checkInterrupted();
    if(!dir.equals(root)&&(!folder(dir)||dir.getParent().equals(root)&&excluded.contains(dir.getFileName().toString())))
     return FileVisitResult.SKIP_SUBTREE;
    return FileVisitResult.CONTINUE;
   }
   @Override public FileVisitResult visitFileFailed(Path file,IOException error){
    unavailable|=visible(file.getFileName().toString());
    return FileVisitResult.CONTINUE;
   }
   @Override public FileVisitResult postVisitDirectory(Path dir,IOException error){
    unavailable|=error!=null;
    return FileVisitResult.CONTINUE;
   }
   @Override public FileVisitResult visitFile(Path file,BasicFileAttributes attrs)throws IOException{
    SpaceLocal.checkInterrupted();
    if(!attrs.isRegularFile()||!visible(file.getFileName().toString()))return FileVisitResult.CONTINUE;
    if(!Files.isReadable(file)){unavailable=true;return FileVisitResult.CONTINUE;}
    if((list.size()&255)==0&&!allowed(c))throw new IOException("Storage access revoked");
    Path relative=root.relativize(file);
    String path=relative.getParent()==null?"Накопитель":relative.getParent().toString();
    if(!"primary".equals(volume))path=volume+"/"+path;
    if(path.length()>2048){unavailable=true;return FileVisitResult.CONTINUE;}
    String name=SpaceFiles.displayName(file.getFileName().toString()),mime=SpaceFiles.mime(null,name);
    chars+=89+name.length()+path.length()+mime.length();
    if(list.size()>=50000||chars>16000000){full=true;return FileVisitResult.TERMINATE;}
    String key=volume+":"+relative;
    long size=attrs.size(),date=Math.max(0,attrs.lastModifiedTime().toMillis());
    Uri local=uri(key,attrs);
    String id=identity(hash,local,name,size,date,mime);
    list.add(new SpaceFile(id,self,name,mime,path,size,date,local,true));
    return FileVisitResult.CONTINUE;
   }
  }
  Walker walker=new Walker();
  for(Map.Entry<String,Path> volume:volumes(c).entrySet()){
   walker.root=volume.getValue();walker.volume=volume.getKey();
   Files.walkFileTree(walker.root,walker);
   if(walker.full)break;
  }
  if(!allowed(c)||!excluded.equals(exclusions(SpaceHub.get(c))))throw new IOException("Storage selection changed");
  truncated=walker.full;
  cloudIncomplete=walker.unavailable||walker.full;
  return list;
 }

 static boolean accessible(SpaceHub hub,SpaceFile file){
  return indexed(hub,file)&&!hub.hidden(file);
 }
 static boolean indexed(SpaceHub hub,SpaceFile file){
  if(!isFile(file.uri)||!hub.self().equals(file.device)||!hub.automatic()||!allowed(hub.app))return false;
  SpaceFile current=hub.lookup(file.device,file.id);
  if(current==null||!file.uri.equals(current.uri)||file.size!=current.size||file.date!=current.date||
    !file.name.equals(current.name)||!file.mime.equals(current.mime)||!file.path.equals(current.path))return false;
  String key=file.uri.getSchemeSpecificPart();
  int slash=key.indexOf('/');
  return slash<0||!exclusions(hub).contains(key.substring(key.indexOf(':')+1,slash));
 }
 private static Path target(Context c,SpaceFile f,boolean managing)throws IOException{
  return target(c,f,managing,volumes(c));
 }
 private static Path target(Context c,SpaceFile f,boolean managing,Map<String,Path> roots)throws IOException{
  SpaceLocal.checkInterrupted();
  SpaceHub hub=SpaceHub.get(c);
  if(!indexed(hub,f)||!managing&&hub.hidden(f))throw new AccessDeniedException("Storage access revoked");
  String key=f.uri.getSchemeSpecificPart();
  int colon=key.indexOf(':');
  if(colon<=0)throw new AccessDeniedException("Invalid volume");
  Path root=roots.get(key.substring(0,colon));
  if(root==null)throw new AccessDeniedException("Volume unavailable");
  String[] parts=key.substring(colon+1).split("/",-1);
  Path path=root;
  for(int i=0;i<parts.length;i++){
   if(!visible(parts[i]))throw new AccessDeniedException("Private path");
   path=path.resolve(parts[i]);
   if(i+1<parts.length&&(!Files.isDirectory(path,LinkOption.NOFOLLOW_LINKS)||!folder(path)))
    throw new AccessDeniedException("Folder unavailable");
  }
  verify(path,f);
  return path;
 }
 private static void verify(Path path,SpaceFile f)throws IOException{
  BasicFileAttributes a=Files.readAttributes(path,BasicFileAttributes.class,LinkOption.NOFOLLOW_LINKS);
  if(!path.toFile().getCanonicalFile().equals(path.toFile()))throw new AccessDeniedException("Path changed");
  verify(a,f);
 }
 private static void verify(BasicFileAttributes a,SpaceFile f)throws IOException{
  if(!a.isRegularFile()||!f.uri.equals(uri(f.uri.getSchemeSpecificPart(),a))||
    a.size()!=f.size||a.lastModifiedTime().toMillis()!=f.date)
   throw new NoSuchFileException("File changed");
 }

 static final class UnversionedSource extends IOException {
  UnversionedSource(){super("Stable source generation unavailable");}
 }
 // Local-only source generation. Do not change any V1 URI or file ID.
 // Bind the indexed identity to the opened inode and nanosecond ctime.
 static pro.veor.notes.cloudlab.CloudPackageWriter.Revision cloudRevisions(Context c,Map<String,SpaceFile> indexed){
  Map<String,Path> roots=volumes(c);
  return id->{
   SpaceFile f=indexed.get(id);
   if(f==null)throw new NoSuchFileException("Unknown source");
   Path path=target(c,f,false,roots);
   java.io.FileDescriptor fd=null;
   try{
    fd=android.system.Os.open(path.toString(),android.system.OsConstants.O_RDONLY|
        android.system.OsConstants.O_NOFOLLOW|android.system.OsConstants.O_CLOEXEC|
        android.system.OsConstants.O_NONBLOCK,0);
    android.system.StructStat info=android.system.Os.fstat(fd);
    verify(path,f);
    android.system.StructStat linked=android.system.Os.lstat(path.toString());
    if(!android.system.OsConstants.S_ISREG(info.st_mode)||info.st_size!=f.size||
       info.st_dev!=linked.st_dev||info.st_ino!=linked.st_ino||
       info.st_ctim.tv_sec!=linked.st_ctim.tv_sec||info.st_ctim.tv_nsec!=linked.st_ctim.tv_nsec||
       info.st_size!=linked.st_size||info.st_mtim.tv_sec!=linked.st_mtim.tv_sec||
       info.st_mtim.tv_nsec!=linked.st_mtim.tv_nsec||!accessible(SpaceHub.get(c),f))
      throw new IOException("Cloud source changed");
    if(info.st_ino<=0||info.st_ctim.tv_sec<=0)throw new UnversionedSource();
    return SpaceCode.hex(SpaceCode.digest("source-generation-v3/"+id+"/"+info.st_dev+"/"+info.st_ino+
        "/"+info.st_size+"/"+info.st_ctim.tv_sec+"/"+info.st_ctim.tv_nsec+
        "/"+info.st_mtim.tv_sec+"/"+info.st_mtim.tv_nsec));
   }catch(android.system.ErrnoException invalid){throw new IOException("Cloud source unavailable");}
   finally{if(fd!=null)try{android.system.Os.close(fd);}catch(android.system.ErrnoException ignored){}}
  };
 }

 // One descriptor for a large source checksum. Do not retain it after a revoked grant,
 // a switched group, a replaced inode or a changed modification time.
 static byte[] hash(Context c,SpaceFile f,MessageDigest digest,BooleanSupplier valid)throws IOException{
  Path path=target(c,f,false);
  ByteBuffer block=ByteBuffer.allocate(SpaceFile.BLOCK);
  try(SeekableByteChannel in=Files.newByteChannel(path,StandardOpenOption.READ,LinkOption.NOFOLLOW_LINKS)){
   if(in.size()!=f.size)throw new IOException("File changed");
   while(in.position()<f.size){
    SpaceLocal.checkInterrupted();
    if(!valid.getAsBoolean())throw new IOException("Access changed");
    block.clear();
    block.limit((int)Math.min(block.capacity(),f.size-in.position()));
    int n=in.read(block);
    if(n<=0)throw new EOFException();
    digest.update(block.array(),0,n);
   }
   if(in.size()!=f.size||!valid.getAsBoolean()||!path.equals(target(c,f,false)))throw new IOException("File changed");
   verify(path,f);
  }
  return digest.digest();
 }
 static byte[] read(Context c,SpaceFile f,long offset,int length)throws IOException{
  Path path=target(c,f,false);
  if(length==0||offset>=f.size)return new byte[0];
  ByteBuffer data=ByteBuffer.allocate((int)Math.min(length,f.size-offset));
  try(SeekableByteChannel in=Files.newByteChannel(path,StandardOpenOption.READ,LinkOption.NOFOLLOW_LINKS)){
   in.position(offset);
   while(data.hasRemaining())if(in.read(data)<=0)throw new EOFException();
   verify(path,f);
   if(!accessible(SpaceHub.get(c),f))throw new AccessDeniedException("Storage access revoked");
   return data.array();
  }
 }

 // As with SAF, bind destructive actions to the current index, version, bin token and permission.
 static int manage(Context c,SpaceFile f,boolean delete,BooleanSupplier valid){
  if(delete&&Build.VERSION.SDK_INT<30)return 1; // Read-only on legacy storage.
  try{
   Path path=target(c,f,true);
   MessageDigest hash=MessageDigest.getInstance("SHA-256");
   String name=SpaceFiles.displayName(path.getFileName().toString());
   if(f.date<=0||!name.equals(f.name)||!identity(hash,f.uri,
      name,f.size,f.date,f.mime).equals(f.id))return 2;
   if(!delete)return 0;
   try(DirectoryStream<Path> parent=Files.newDirectoryStream(path.getParent())){
    if(!valid.getAsBoolean())return 3;
    if(!path.equals(target(c,f,true)))return 2;
    if(!valid.getAsBoolean())return 3;
    verify(path,f);
    if(parent instanceof SecureDirectoryStream){
     // Validate the entry relative to the very same directory handle used for deletion.
     SecureDirectoryStream<Path> directory=(SecureDirectoryStream<Path>)parent;
     verify(directory.getFileAttributeView(path.getFileName(),BasicFileAttributeView.class,
       LinkOption.NOFOLLOW_LINKS).readAttributes(),f);
     directory.deleteFile(path.getFileName());
    }else Files.delete(path);
   }
   return Files.notExists(path,LinkOption.NOFOLLOW_LINKS)?0:3;
  }catch(SecurityException|AccessDeniedException e){return 1;}
  catch(NoSuchFileException e){return 2;}
  catch(IOException|NoSuchAlgorithmException|RuntimeException e){return 3;}
 }
}
