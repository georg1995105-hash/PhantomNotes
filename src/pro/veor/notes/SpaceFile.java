package pro.veor.notes;

import android.content.Context;
import android.media.MediaDataSource;
import android.net.Uri;
import java.io.*;

final class SpaceFile {
    static final int BLOCK=256*1024;
    final String id,device,name,mime,path,binStamp;
    final long size,date;
    final Uri uri;
    final boolean local,online;
    final SpaceCloudCatalog.Read cloud;
    SpaceFile(String id,String device,String name,String mime,String path,long size,long date,Uri uri,boolean online){
        this(id,device,name,mime,path,size,date,uri,online,"",null);
    }
    static SpaceFile cloud(String id,String device,String name,String mime,String path,long size,long date,boolean sourceOnline,
                           SpaceCloudCatalog.Read source){
        if(source==null||size<0)throw new IllegalArgumentException("Cloud row must have known bytes");
        return new SpaceFile(id,device,name,mime,path,size,date,null,sourceOnline,"",source);
    }
    private SpaceFile(String id,String device,String name,String mime,String path,long size,long date,Uri uri,boolean online,String stamp,
                      SpaceCloudCatalog.Read cloud){
        binStamp=stamp;this.cloud=cloud;
        this.id=id;this.device=device;this.name=name;this.mime=mime;this.path=path;
        this.size=size;this.date=date;this.uri=uri;this.online=online;local=uri!=null;
    }
    SpaceFile withCloud(SpaceCloudCatalog.Read bound){
        return cloud==bound?this:new SpaceFile(id,device,name,mime,path,size,date,uri,online,binStamp,bound);
    }
    SpaceFile stamped(String stamp){
        return stamp.equals(binStamp)?this:new SpaceFile(id,device,name,mime,path,size,date,uri,online,stamp,cloud);
    }
    SpaceFile available(boolean yes){
        return yes==online?this:new SpaceFile(id,device,name,mime,path,size,date,uri,yes,binStamp,cloud);
    }
    MediaDataSource source(Context context)throws IOException {
        final SpaceHub hub=SpaceHub.get(context);
        final int group=hub.session();
        return new MediaDataSource(){
            private volatile boolean closed;
            private volatile SpaceCloudCatalog.Session cloudSession;
            // Android's MP4 extractor alternates between the sample table and media data.
            // Keep a small number of aligned ranges so seeks don't refetch the header.
            private final java.util.LinkedHashMap<Long,byte[]> ranges=
                new java.util.LinkedHashMap<Long,byte[]>(8,.75f,true){
                    protected boolean removeEldestEntry(java.util.Map.Entry<Long,byte[]> e){
                        boolean evict=size()>(cloud!=null?3:6);
                        if(evict&&cloud!=null)java.util.Arrays.fill(e.getValue(),(byte)0);
                        return evict;
                    }
                };
            public long getSize(){return size;}
            public synchronized int readAt(long pos,byte[] buf,int off,int len)throws IOException{
                if(closed||pos<0||!local&&(group!=hub.session()||!hub.current(SpaceFile.this))||cloud!=null&&!cloud.online())throw new IOException();
                if(local&&SpaceAuto.isFile(uri)&&!SpaceAuto.accessible(hub,SpaceFile.this))throw new IOException();
                if(len==0)return 0;
                if(size>=0&&pos>=size)return -1;
                int pageSize=cloud==null?BLOCK:1024*1024;
                long start=pos-pos%pageSize;
                byte[] page=ranges.get(start);
                if(page==null){
                    int length=(int)(size<0?pageSize:Math.min(pageSize,size-start));
                    if(cloud!=null){
                        if(cloudSession==null)cloudSession=cloud.open();
                        if(closed){cloudSession.close();throw new IOException();}
                        page=cloudSession.read(start,length);
                    }else page=hub.read(SpaceFile.this,start,length);
                    if(closed||!local&&(group!=hub.session()||!hub.current(SpaceFile.this))){
                        if(cloud!=null)java.util.Arrays.fill(page,(byte)0);
                        throw new IOException();
                    }
                    ranges.put(start,page);
                }
                int first=(int)(pos-start);
                if(first>=page.length)return -1;
                int count=Math.min(len,page.length-first);
                System.arraycopy(page,first,buf,off,count);
                return count;
            }
            public void close(){
                closed=true;
                SpaceCloudCatalog.Session cloudRead=cloudSession;
                if(cloudRead!=null)cloudRead.close(); // close TLS before waiting on readAt monitor
                synchronized(this){
                    if(cloudSession!=null&&cloudSession!=cloudRead)cloudSession.close();
                    if(cloud!=null){for(byte[] page:ranges.values())java.util.Arrays.fill(page,(byte)0);ranges.clear();}
                }
            }
        };
    }
    InputStream stream(Context c)throws IOException{
        MediaDataSource src=source(c);
        return new InputStream(){
            long pos;
            public int read()throws IOException{byte[] one=new byte[1];return read(one,0,1)<0?-1:one[0]&255;}
            public int read(byte[] b,int off,int len)throws IOException{
                int n=src.readAt(pos,b,off,len);
                if(n>0)pos+=n;
                return n;
            }
            public long skip(long n){
                long step=Math.min(Math.max(0,n),(size<0?Long.MAX_VALUE:size)-pos);
                pos+=step;return step;
            }
            public void close()throws IOException{src.close();}
        };
    }
}
