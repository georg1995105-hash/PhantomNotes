package pro.veor.notes;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** Builds one immutable-by-convention snapshot off the UI thread, including the viewer's index order. */
final class SpaceUiCatalog {
    static final int HOME=-1, ALL=0, PHOTO=1, VIDEO=2, DOCUMENT=3, FOLDERS=4, APP=5, ARCHIVE=6, AUDIO=7, OTHER=8, PDF=9, MARKDOWN=10, HTML=11;
    static final String[] TITLES={"Все файлы","Фото","Видео","Документы","Папки",
            "Приложения","Архивы","Аудио","Другие","PDF","Markdown","HTML"};
    static final int[] TYPES={PHOTO,VIDEO,APP,ARCHIVE,PDF,MARKDOWN,HTML,DOCUMENT,AUDIO,OTHER,FOLDERS};
    static final String[] SORT={"Сначала новые","Сначала старые","По названию","Сначала большие","Сначала маленькие"};
    static final String[] STATUS={"Все устройства","В сети","Не в сети"};

    static final class Folder {
        final String device, path, name, key;
        long date, size;
        int count;
        Level children;
        Folder(String device,String path){
            this.device=device;
            key=folderKey(device,path);
            this.path=path;
            name=path.isEmpty()?"Корневая папка":path.substring(path.lastIndexOf('/')+1);
        }
        void add(SpaceFile f){
            ++count;
            date=Math.max(date,f.date);
            if(size<0 || f.size<0 || size>Long.MAX_VALUE-f.size)size=-1;
            else size+=f.size;
        }
    }

    // Only expanded branches allocate a level. Each file run is the viewer's own ordered list.
    private static final class Level {
        final Map<String,Folder> byPath=new HashMap<>();
        final List<SpaceFile> files=new ArrayList<>();
    }

    static final class Tile {
        final Object heading;
        final String key;
        final boolean expanded;
        final int row,column;
        int child=-1;
        Tile(Object heading,String key,boolean expanded,int row,int column){
            this.heading=heading;this.key=key;this.expanded=expanded;this.row=row;this.column=column;
        }
    }

    // One recycled grid row of folder icons, or a full-width run of files.
    static final class Block {
        final int start;
        final Tile parent;
        final Tile[] tiles;
        final List<SpaceFile> group;
        Block(int start,Tile parent,Tile[] tiles,List<SpaceFile> group){
            this.start=start;this.parent=parent;this.tiles=tiles;this.group=group;
        }
        Object item(int index){return group==null?tiles:group.get(index-start);}
    }

    final int columns;
    boolean recent;
    Tile openType;
    private final List<Block> blocks=new ArrayList<>();
    private int rows;
    final List<SpaceFile> files;
    final List<Folder> folders=new ArrayList<>();
    final boolean noSources,home;
    final int[] types;
    final int[] counts=new int[TITLES.length];
    int count(){return rows;}
    int childOf(String key){
        if(key!=null)for(Block block:blocks)if(block.tiles!=null)
            for(Tile tile:block.tiles)if(key.equals(tile.key))return tile.child;
        return -1;
    }
    Block block(int index){
        int lo=0,hi=blocks.size();
        while(lo+1<hi){
            int mid=(lo+hi)>>>1;
            if(blocks.get(mid).start>index)hi=mid;
            else lo=mid;
        }
        return blocks.get(lo);
    }
    static String categoryKey(int type){return "type:"+type;}
    static String folderKey(String device,String path){
        // Siblings share a prefix. A single expanded tile per level keeps separate folders distinct.
        java.util.Base64.Encoder enc=java.util.Base64.getEncoder();
        int slash=path.lastIndexOf('/');
        String parent=slash<0?"root":device+":"+enc.encodeToString(path.substring(0,slash).getBytes(java.nio.charset.StandardCharsets.UTF_8));
        return parent+"|"+device+":"+enc.encodeToString(path.getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }
    static Set<String> toggle(Set<String> old,String key){
        Set<String> next=new java.util.HashSet<>(old);
        if(!next.remove(key)){
            String prefix=key.startsWith("type:")?"type:":key.substring(0,key.indexOf('|')+1);
            next.removeIf(k->k.startsWith(prefix));
            next.add(key);
        }
        return next;
    }

    // The local setting affects only the category cards. Searches and the full list include every type.
    static int[] visibleTypes(Set<String> hidden){
        if(hidden.isEmpty())return TYPES;
        int[] visible=new int[TYPES.length];
        int n=0;
        for(int type:TYPES)if(!hidden.contains(String.valueOf(type)))visible[n++]=type;
        return java.util.Arrays.copyOf(visible,n);
    }

    static int kind(SpaceFile f){
        String mime=f.mime==null?"":f.mime.toLowerCase(Locale.ROOT);
        int dot=f.name.lastIndexOf('.');
        String ext=dot<0?"":f.name.substring(dot+1).toLowerCase(Locale.ROOT);
        // Providers often advertise Android packages and office documents as generic ZIP files.
        switch(ext){
            case "pdf":return PDF;
            case "md":case "markdown":case "mdown":case "mkd":case "mkdn":return MARKDOWN;
            case "html":case "htm":case "xhtml":return HTML;
            case "apk":case "apks":case "xapk":case "apkm":case "aab":return APP;
            case "zip":case "zipx":case "rar":case "7z":case "tar":case "gz":case "tgz":
            case "bz":case "bz2":case "tbz":case "tbz2":case "xz":case "txz":case "zst":
            case "tzst":case "lz":case "lzma":case "lz4":case "cab":case "arj":case "jar":
            case "war":case "cpio":case "lha":case "lzh":case "br":case "z":return ARCHIVE;
        }
        if(mime.equals("application/vnd.android.package-archive"))return APP;
        if(mime.startsWith("image/"))return PHOTO;
        if(mime.startsWith("video/"))return VIDEO;
        if(mime.startsWith("audio/")||mime.equals("application/ogg"))return AUDIO;
        if(mime.contains("pdf"))return PDF;
        if(mime.contains("markdown"))return MARKDOWN;
        if(mime.equals("text/html")||mime.equals("application/xhtml+xml"))return HTML;
        if(mime.startsWith("text/")||mime.contains("office")||mime.contains("opendocument")
                ||mime.contains("msword")||mime.contains("excel")||mime.contains("powerpoint"))return DOCUMENT;
        switch(ext){
            case "jpg":case "jpeg":case "webp":case "png":case "gif":case "heic":
            case "heif":case "avif":case "bmp":case "dng":return PHOTO;
            case "mp4":case "mkv":case "mov":case "avi":case "webm":case "m4v":
            case "3gp":case "ts":case "mpeg":return VIDEO;
            case "doc":case "docx":case "xls":case "xlsx":case "ppt":case "pptx":
            case "odt":case "ods":case "odp":case "txt":case "csv":
            case "epub":case "fb2":case "djvu":case "rtf":case "json":case "log":return DOCUMENT;
            case "mp3":case "wav":case "flac":case "aac":case "m4a":case "m4b":case "wma":
            case "opus":case "ogg":case "oga":case "amr":case "aif":case "aiff":case "alac":
            case "mid":case "midi":case "ape":case "ac3":case "dts":case "mka":return AUDIO;
        }
        switch(mime){
            case "application/zip":case "application/x-zip":case "application/x-zip-compressed":
            case "application/vnd.rar":case "application/x-rar":case "application/x-rar-compressed":
            case "application/x-7z-compressed":case "application/x-tar":case "application/x-compressed-tar":
            case "application/gzip":case "application/x-gzip":case "application/x-bzip2":
            case "application/x-xz":case "application/zstd":case "application/java-archive":return ARCHIVE;
        }
        return OTHER;
    }

    static String path(String raw){
        if(raw==null)return "";
        int a=0,b=raw.length();
        while(a<b&&raw.charAt(a)=='/')a++;
        while(b>a&&raw.charAt(b-1)=='/')b--;
        String p=raw.substring(a,b);
        return p.contains("//")?p.replaceAll("/+","/"):p;
    }

    private static int compare(int sort,long dateA,long dateB,long sizeA,long sizeB,String nameA,String nameB){
        int result=0;
        if(sort==2)result=nameA.compareToIgnoreCase(nameB);
        if(sort==3||sort==4){
            if(sizeA<0||sizeB<0)result=Boolean.compare(sizeA<0,sizeB<0);
            else result=sort==3?Long.compare(sizeB,sizeA):Long.compare(sizeA,sizeB);
        }
        if(result!=0)return result;
        if(dateA<=0||dateB<=0)result=Boolean.compare(dateA<=0,dateB<=0);
        else result=sort==1?Long.compare(dateA,dateB):Long.compare(dateB,dateA);
        return result==0?nameA.compareToIgnoreCase(nameB):result;
    }

    // Top level is null. An empty path denotes a device's files without a parent directory.
    SpaceUiCatalog(List<SpaceFile> source,String device,int status,int category,String owner,String directory,String search,int sort){
        this(source,device,status,category,owner,directory,search,sort,TYPES);
    }
    SpaceUiCatalog(List<SpaceFile> source,String device,int status,int category,String owner,String directory,String search,int sort,int[] visible){
        this(source,device,status,category,owner,directory,search,sort,visible,java.util.Collections.emptySet(),2,false);
    }
    SpaceUiCatalog(List<SpaceFile> source,String device,int status,int category,String owner,String directory,
                   String search,int sort,int[] visible,Set<String> expanded,int columns,boolean collapsed){
        noSources=source.isEmpty();home=category==HOME;types=visible;this.columns=columns;
        String query=search.trim().toLowerCase(Locale.ROOT);
        String prefix=directory==null||directory.isEmpty()?"":directory+"/";
        Level root=new Level();
        files=root.files;
        int n=collapsed?Math.min(columns,visible.length):visible.length;
        int open=HOME;
        if(home)for(int i=0;i<n;i++)if(expanded.contains(categoryKey(visible[i])))open=visible[i];
        recent=home&&open==HOME;
        int order=recent?0:sort;
        Comparator<Folder> byFolder=(a,b)->compare(order,a.date,b.date,a.size,b.size,a.name,b.name);
        Comparator<SpaceFile> byFile=(a,b)->compare(order,a.date,b.date,a.size,b.size,a.name,b.name);
        byFolder=byFolder.thenComparing(f->f.device).thenComparing(f->f.path);
        byFile=byFile.thenComparing(f->f.device).thenComparing(f->f.id);
        java.util.PriorityQueue<SpaceFile> latest=recent?new java.util.PriorityQueue<>(9,byFile.reversed()):null;
        for(SpaceFile f:source){
            if(Thread.currentThread().isInterrupted())return;
            if(device!=null&&!device.equals(f.device))continue;
            if(status==1&&!f.online||status==2&&f.online)continue;
            if(home){
                int type=kind(f);
                counts[type]++;counts[FOLDERS]++;
                if(recent){
                    latest.offer(f);
                    if(latest.size()>8)latest.poll();
                    continue;
                }
                if(open!=FOLDERS){
                    if(type==open)files.add(f);
                    continue;
                }
            }else if(category!=ALL&&category!=FOLDERS&&category!=kind(f))continue;
            if(home||category==FOLDERS){
                String p=path(f.path);
                if(directory!=null){
                    if(!f.device.equals(owner))continue;
                    if(!p.equals(directory)&&(directory.isEmpty()||!p.startsWith(prefix)))continue;
                }
                if(query.isEmpty()&&(directory==null||!p.equals(directory))){
                    addPath(root,f,p,prefix.length(),expanded);
                    continue;
                }
            }
            if(!query.isEmpty()&&!f.name.toLowerCase(Locale.ROOT).contains(query)
                    &&!path(f.path).toLowerCase(Locale.ROOT).contains(query))continue;
            files.add(f);
        }
        if(home){
            if(counts[FOLDERS]==0||visible.length==0)return;
            Tile[] row=null;
            for(int i=0;i<n;i++){
                int col=i%columns;
                if(col==0){
                    row=new Tile[Math.min(n-i,columns)];
                    blocks.add(new Block(rows++,null,row,null));
                }
                int type=visible[i];
                row[col]=new Tile(type,categoryKey(type),type==open,rows-1,col);
                if(type==open)openType=row[col];
            }
            if(recent)files.addAll(latest);
            else openType.child=rows;
        }
        addLevel(root,openType,byFolder,byFile);
    }

    private static void addPath(Level level,SpaceFile file,String path,int offset,Set<String> expanded){
        while(true){
            int slash=path.indexOf('/',offset);
            String child=slash<0?path:path.substring(0,slash);
            String key=file.device+":"+child;
            Folder folder=level.byPath.get(key);
            if(folder==null){
                folder=new Folder(file.device,child);
                if(expanded.contains(folder.key))folder.children=new Level();
                level.byPath.put(key,folder);
            }
            folder.add(file);
            level=folder.children;
            if(level==null)return;
            if(slash<0){level.files.add(file);return;}
            offset=slash+1;
        }
    }

    private void addLevel(Level level,Tile parent,Comparator<Folder> byFolder,Comparator<SpaceFile> byFile){
        List<Folder> children=parent==null?folders:new ArrayList<>();
        children.addAll(level.byPath.values());
        children.sort(byFolder);
        Tile[] row=null;
        Tile selected=null;
        Level next=null;
        for(int i=0;i<children.size();i++){
            if(Thread.currentThread().isInterrupted())return;
            Folder folder=children.get(i);
            int col=i%columns;
            if(col==0){
                row=new Tile[Math.min(columns,children.size()-i)];
                blocks.add(new Block(rows++,parent,row,null));
            }
            row[col]=new Tile(folder,folder.key,folder.children!=null,rows-1,col);
            if(folder.children!=null){
                selected=row[col];next=folder.children;folder.children=null;
            }
        }
        if(next!=null){
            selected.child=rows;
            addLevel(next,selected,byFolder,byFile);
        }else if(!level.files.isEmpty()){
            level.files.sort(byFile);
            blocks.add(new Block(rows,parent,null,level.files));
            rows+=level.files.size();
        }
    }
}
