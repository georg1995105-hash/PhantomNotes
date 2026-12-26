package pro.veor.notes;

import java.text.Collator;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** Builds one immutable-by-convention snapshot off the UI thread, including the viewer's index order. */
final class SpaceUiCatalog {
    static final int SELECTION_LIMIT=100;
    static String versionKey(SpaceFile f){
        // Device and file IDs are protocol identifiers, never user-supplied names.
        return f.device+"\n"+f.id+"\n"+f.size+"\n"+f.date+"\n"+f.binStamp+"\n"+
                f.name.length()+":"+f.name+f.path.length()+":"+f.path+f.mime+(f.cloud==null?"":"\ncloud:"+f.cloud.token());
    }
    static boolean selectRange(List<SpaceFile> files,int from,int to,Map<String,SpaceFile> keep,
                               Map<String,SpaceFile> chosen){
        chosen.clear();chosen.putAll(keep);
        int step=from>to?-1:1;
        for(int p=from;;p+=step){
            SpaceFile f=files.get(p);
            String key=versionKey(f);
            if(chosen.size()>=SELECTION_LIMIT&&!chosen.containsKey(key))return true;
            chosen.put(key,f);
            if(p==to)return false;
        }
    }
    static boolean phoneMediaColumns(int smallestWidthDp,boolean tv){
        return !tv&&smallestWidthDp<600;
    }
    static int mediaColumns(int smallestWidthDp,float paneDp,boolean tv,int preference){
        if(tv)return paneDp>=610?6:5;
        if(!phoneMediaColumns(smallestWidthDp,false))return paneDp>=930?7:paneDp>=700?6:5;
        if(preference==3||preference==4)return preference;
        return paneDp>=366?4:3;
    }
    static int categoryColumns(int count){
        return count<=3?Math.max(1,count):(count+1)/2;
    }
    static int categoryGridColumns(int count,float paneDp,float fontScale,boolean tv){
        float min=(tv?104f:74f)*Math.max(1f,fontScale);
        int fit=Math.max(1,(int)((paneDp+6)/(min+6)));
        return Math.min(categoryColumns(count),fit);
    }
    static int categoryMove(int index,int count,int columns,int dx,int dy){
        int col=index%columns+dx,row=index/columns+dy;
        if(row<0||col<0||col>=columns||row*columns>=count)return -1;
        int at=row*columns+col;
        return at<count?at:dy>0?count-1:-1;
    }
    static int[] categoryWidths(int width,int gap,int[] minimum){
        for(int columns=minimum.length;columns>0;columns--){
            int[] spans=new int[columns];
            for(int i=0;i<minimum.length;i++)spans[i%columns]=Math.max(spans[i%columns],minimum[i]);
            int remaining=width-(columns-1)*gap;
            for(int w:spans)remaining-=w;
            if(remaining<0)continue;
            while(remaining-->0){
                int least=0;
                for(int i=1;i<columns;i++)if(spans[i]<spans[least])least=i;
                spans[least]++;
            }
            return spans;
        }
        return new int[]{Math.max(1,width)};
    }
    static final int HOME=-1, ALL=0, PHOTO=1, VIDEO=2, DOCUMENT=3, FOLDERS=4, APP=5, ARCHIVE=6, AUDIO=7, OTHER=8, PDF=9, MARKDOWN=10, HTML=11;
    static final String[] TITLES={"Все файлы","Фото","Видео","Документы","Папки",
            "APK","Архивы","Аудио","Другие","PDF","Markdown","HTML"};
    static final int[] TYPES={PHOTO,VIDEO,APP,ARCHIVE,PDF,MARKDOWN,HTML,DOCUMENT,AUDIO,OTHER};
    static final String[] SORT={"Сначала новые","Сначала старые","По названию","Сначала большие","Сначала маленькие"};
    static final int SAVED=3;
    static final String[] STATUS={"Все устройства","В сети","Не в сети","Загруженные"};
    static boolean acceptsDevice(int status,boolean live){
        return status!=1&&status!=2||(status==1)==live;
    }

    static final class Folder {
        final String device, path, name;
        long date, size;
        int count;
        Folder(String device,String path){
            this.device=device;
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

    static final class Tile {
        final Object heading;
        final int row,column;
        Tile(Object heading,int row,int column){
            this.heading=heading;this.row=row;this.column=column;
        }
    }

    // One recycled grid row of folder icons, or a full-width run of files.
    static final class Block {
        final int start;
        final Tile[] tiles;
        final List<SpaceFile> group;
        Block(int start,Tile[] tiles,List<SpaceFile> group){
            this.start=start;this.tiles=tiles;this.group=group;
        }
        Object item(int index){return group==null?tiles:group.get(index-start);}
    }

    final int columns;
    final boolean recent;
    final int categoryRows;
    private final List<Block> blocks=new ArrayList<>();
    private int rows;
    final List<SpaceFile> files;
    final List<Folder> folders=new ArrayList<>();
    final boolean noSources,home;
    final int[] types;
    final int[] counts=new int[TITLES.length];
    int count(){return rows;}
    Block block(int index){
        int lo=0,hi=blocks.size();
        while(lo+1<hi){
            int mid=(lo+hi)>>>1;
            if(blocks.get(mid).start>index)hi=mid;
            else lo=mid;
        }
        return blocks.get(lo);
    }
    // Stable adapter IDs are only for Android focus/recycling. File operations,
    // selection and scroll anchoring always use the full, un-hashed identity.
    long rowId(int row){
        Block b=block(row);
        if(b.group!=null){
            SpaceFile f=b.group.get(row-b.start);
            return viewId(1,f.device,f.id);
        }
        if(home)return (Integer)b.tiles[0].heading;
        Folder f=(Folder)b.tiles[0].heading;
        return viewId(2,f.device,f.path);
    }
    private static long viewId(int kind,String device,String id){
        long h=0xcbf29ce484222325L;
        for(int i=0;i<device.length();i++)h=(h^device.charAt(i))*0x100000001b3L;
        h*=0x100000001b3L;
        for(int i=0;i<id.length();i++)h=(h^id.charAt(i))*0x100000001b3L;
        return ((long)kind<<60)|(h&0xfffffffffffffffL);
    }

    // A rescan recreates records even if their visible content is identical. Compare
    // immutable fields off-thread, not references or lossy hashes. Connectivity and
    // copy progress are rendered separately for the currently visible cells.
    boolean sameRows(SpaceUiCatalog old){
        if(old==null||home!=old.home||noSources!=old.noSources||columns!=old.columns||categoryRows!=old.categoryRows
                ||rows!=old.rows||files.size()!=old.files.size()||folders.size()!=old.folders.size()
                ||!java.util.Arrays.equals(types,old.types)||!java.util.Arrays.equals(counts,old.counts))return false;
        for(int i=0;i<files.size();i++){
            SpaceFile a=files.get(i),b=old.files.get(i);
            if(a==b)continue;
            if(a.size!=b.size||a.date!=b.date||!a.id.equals(b.id)||!a.device.equals(b.device)
                    ||!a.name.equals(b.name)||!a.mime.equals(b.mime)||!a.path.equals(b.path)
                    ||!a.binStamp.equals(b.binStamp)||!java.util.Objects.equals(a.uri,b.uri)
                    ||!java.util.Objects.equals(a.cloud==null?null:a.cloud.token(),b.cloud==null?null:b.cloud.token()))return false;
        }
        for(int i=0;i<folders.size();i++){
            Folder a=folders.get(i),b=old.folders.get(i);
            if(a.count!=b.count||a.size!=b.size||a.date!=b.date||!a.path.equals(b.path)
                    ||!a.device.equals(b.device))return false;
        }
        return true;
    }

    // Re-anchor the top visible file or folder when rows arrive above it.
    // The same filename on a different device must never be its replacement.
    int anchor(SpaceUiCatalog old,int row){
        if(old==null||row<0||row>=old.count()||count()==0)return -1;
        Block before=old.block(row);
        if(before.group!=null){
            SpaceFile first=before.group.get(row-before.start);
            for(int i=0;i<files.size();i++){
                SpaceFile now=files.get(i);
                if(now.id.equals(first.id)&&now.device.equals(first.device))return count()-files.size()+i;
            }
        }else if(!old.home&&!home){
            Folder first=(Folder)before.tiles[0].heading;
            for(int i=0;i<folders.size();i++){
                Folder now=folders.get(i);
                if(now.path.equals(first.path)&&now.device.equals(first.device))return i/columns;
            }
        }
        return Math.min(row,count()-1);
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
        if(mime.contains("office")||mime.contains("opendocument")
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
        // Generic text from a provider must not hide a recognized media suffix.
        // Specific MIME types above still outrank these fallback suffixes.
        if(mime.startsWith("text/"))return DOCUMENT;
        switch(mime){
            case "application/zip":case "application/x-zip":case "application/x-zip-compressed":
            case "application/vnd.rar":case "application/x-rar":case "application/x-rar-compressed":
            case "application/x-7z-compressed":case "application/x-tar":case "application/x-compressed-tar":
            case "application/gzip":case "application/x-gzip":case "application/x-bzip2":
            case "application/x-xz":case "application/zstd":case "application/java-archive":return ARCHIVE;
        }
        return OTHER;
    }

    static boolean xhtml(SpaceFile file){
        String name=file.name.toLowerCase(Locale.ROOT);
        // On ambiguous providers the explicit document extension determines
        // the parser; typed XHTML without a known suffix is still supported.
        if(name.endsWith(".xhtml"))return true;
        if(name.endsWith(".html")||name.endsWith(".htm"))return false;
        return "application/xhtml+xml".equalsIgnoreCase(file.mime);
    }

    static String path(String raw){
        if(raw==null)return "";
        int a=0,b=raw.length();
        while(a<b&&raw.charAt(a)=='/')a++;
        while(b>a&&raw.charAt(b-1)=='/')b--;
        String p=raw.substring(a,b);
        return p.contains("//")?p.replaceAll("/+","/"):p;
    }

    static int sortMode(int value){return value>=0&&value<SORT.length?value:0;}

    /** Locale-aware text and numeric runs of arbitrary length; only order changes, not names. */
    private static final class NameOrder implements Comparator<String> {
        private final Collator letters=Collator.getInstance(Locale.getDefault());
        NameOrder(){letters.setStrength(Collator.SECONDARY);}
        private static int digit(String s,int p){return Character.digit(s.codePointAt(p),10);}
        private static int end(String s,int p,boolean number){
            while(p<s.length()&&(digit(s,p)>=0)==number)p+=Character.charCount(s.codePointAt(p));
            return p;
        }
        private static int significant(String s,int p,int end){
            while(p<end&&digit(s,p)==0)p+=Character.charCount(s.codePointAt(p));
            return p;
        }
        @Override public int compare(String a,String b){
            if(a.equals(b))return 0;
            int i=0,j=0,padding=0;
            while(i<a.length()&&j<b.length()){
                boolean numeric=digit(a,i)>=0,other=digit(b,j)>=0;
                if(numeric!=other)return numeric?-1:1;
                int x=end(a,i,numeric),y=end(b,j,numeric),order;
                if(numeric){
                    int p=significant(a,i,x),q=significant(b,j,y);
                    order=Integer.compare(a.codePointCount(p,x),b.codePointCount(q,y));
                    if(order!=0)return order;
                    while(p<x&&q<y){
                        order=Integer.compare(digit(a,p),digit(b,q));
                        if(order!=0)return order;
                        p+=Character.charCount(a.codePointAt(p));q+=Character.charCount(b.codePointAt(q));
                    }
                    // 2 before 02 if all significant chunks otherwise match.
                    if(padding==0)padding=Integer.compare(a.codePointCount(i,x),b.codePointCount(j,y));
                }else if(x-i!=y-j||!a.regionMatches(i,b,j,x-i)){
                    order=letters.compare(a.substring(i,x),b.substring(j,y));
                    if(order!=0)return order;
                }
                i=x;j=y;
            }
            if(i<a.length()||j<b.length())return i<a.length()?1:-1;
            return padding!=0?padding:a.compareTo(b);
        }
    }

    private static int compare(int sort,long dateA,long dateB,long sizeA,long sizeB,String nameA,String nameB,NameOrder names){
        int result=0;
        if(sort==3||sort==4){
            if(sizeA<0||sizeB<0)result=Boolean.compare(sizeA<0,sizeB<0);
            else result=sort==3?Long.compare(sizeB,sizeA):Long.compare(sizeA,sizeB);
        }else if(sort!=2){
            if(dateA<=0||dateB<=0)result=Boolean.compare(dateA<=0,dateB<=0);
            else result=sort==1?Long.compare(dateA,dateB):Long.compare(dateB,dateA);
        }
        // Unrelated metadata must not reshuffle equal names/sizes.
        return result!=0?result:names.compare(nameA,nameB);
    }

    // Top level is null. An empty path denotes a device's files without a parent directory.
    SpaceUiCatalog(List<SpaceFile> source,String device,int status,int category,String owner,String directory,String search,int sort){
        this(source,device,status,category,owner,directory,search,sort,TYPES);
    }
    SpaceUiCatalog(List<SpaceFile> source,String device,int status,int category,String owner,String directory,String search,int sort,int[] visible){
        this(source,device,status,category,owner,directory,search,sort,visible,2,false);
    }
    SpaceUiCatalog(List<SpaceFile> source,String device,int status,int category,String owner,String directory,
                   String search,int sort,int[] visible,int columns,boolean collapsed){
        noSources=source.isEmpty();home=category==HOME;types=visible;this.columns=columns;
        String query=search.trim().toLowerCase(Locale.ROOT);
        String prefix=directory==null||directory.isEmpty()?"":directory+"/";
        Map<String,Folder> byPath=new HashMap<>();
        files=new ArrayList<>();
        int n=collapsed?0:visible.length;
        // A category always opens a separate screen. Ignore saved inline selections from 1.4.1.
        categoryRows=home?(n+columns-1)/columns:0;
        recent=home;
        int order=recent?0:sortMode(sort);
        NameOrder names=new NameOrder();
        Comparator<Folder> byFolder=(a,b)->compare(order,a.date,b.date,a.size,b.size,a.name,b.name,names);
        Comparator<SpaceFile> byFile=(a,b)->compare(order,a.date,b.date,a.size,b.size,a.name,b.name,names);
        byFolder=byFolder.thenComparing(f->f.device).thenComparing(f->f.path);
        byFile=byFile.thenComparing(f->f.device).thenComparing(f->f.id);
        java.util.PriorityQueue<SpaceFile> latest=recent?new java.util.PriorityQueue<>(9,byFile.reversed()):null;
        for(SpaceFile f:source){
            if(Thread.currentThread().isInterrupted())return;
            if(device!=null&&!device.equals(f.device))continue;
            if(!acceptsDevice(status,f.online))continue;
            if(home){
                int type=kind(f);
                counts[type]++;counts[FOLDERS]++;
                latest.offer(f);
                if(latest.size()>8)latest.poll();
                continue;
            }else if(category!=ALL&&category!=FOLDERS&&category!=kind(f))continue;
            if(category==FOLDERS){
                String p=path(f.path);
                if(directory!=null){
                    if(!f.device.equals(owner))continue;
                    if(!p.equals(directory)&&(directory.isEmpty()||!p.startsWith(prefix)))continue;
                }
                if(query.isEmpty()&&(directory==null||!p.equals(directory))){
                    int slash=p.indexOf('/',prefix.length());
                    String child=slash<0?p:p.substring(0,slash);
                    byPath.computeIfAbsent(f.device+":"+child,key->new Folder(f.device,child)).add(f);
                    continue;
                }
            }
            if(!query.isEmpty()&&!f.name.toLowerCase(Locale.ROOT).contains(query)
                    &&!path(f.path).toLowerCase(Locale.ROOT).contains(query))continue;
            files.add(f);
        }
        if(home){
            if(counts[FOLDERS]==0)return;
            files.addAll(latest);
        }
        folders.addAll(byPath.values());
        folders.sort(byFolder);
        int cards=home?n:folders.size();
        int perRow=home?Math.max(1,n):columns;
        for(int i=0;i<cards;i+=perRow){
            if(Thread.currentThread().isInterrupted())return;
            Tile[] row=new Tile[Math.min(perRow,cards-i)];
            for(int col=0;col<row.length;col++){
                Object heading=home?Integer.valueOf(visible[i+col]):folders.get(i+col);
                row[col]=new Tile(heading,rows,col);
            }
            blocks.add(new Block(rows++,row,null));
        }
        if(!files.isEmpty()){
            files.sort(byFile);
            blocks.add(new Block(rows,null,files));
            rows+=files.size();
        }
    }
}
