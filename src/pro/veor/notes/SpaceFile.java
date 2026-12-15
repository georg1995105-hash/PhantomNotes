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
    SpaceFile(String id,String device,String name,String mime,String path,long size,long date,Uri uri,boolean online){
        this(id,device,name,mime,path,size,date,uri,online,"");
    }
    private SpaceFile(String id,String device,String name,String mime,String path,long size,long date,Uri uri,boolean online,String stamp){
        binStamp=stamp;
        this.id=id;this.device=device;this.name=name;this.mime=mime;this.path=path;
        this.size=size;this.date=date;this.uri=uri;this.online=online;local=uri!=null;
    }
    SpaceFile stamped(String stamp){
        return stamp.equals(binStamp)?this:new SpaceFile(id,device,name,mime,path,size,date,uri,online,stamp);
    }
    SpaceFile available(boolean yes){
        return yes==online?this:new SpaceFile(id,device,name,mime,path,size,date,uri,yes,binStamp);
    }
    MediaDataSource source(Context context)throws IOException {
        final SpaceHub hub=SpaceHub.get(context);
        final int group=hub.session();
        return new MediaDataSource(){
            private volatile boolean closed;
            // Android's MP4 extractor alternates between the sample table and media data.
            // Keep a small number of aligned ranges so seeks don't refetch the header.
            private final java.util.LinkedHashMap<Long,byte[]> ranges=
                new java.util.LinkedHashMap<Long,byte[]>(8,.75f,true){
                    protected boolean removeEldestEntry(java.util.Map.Entry<Long,byte[]> e){return size()>6;}
                };
            public long getSize(){return size;}
            public synchronized int readAt(long pos,byte[] buf,int off,int len)throws IOException{
                if(closed||pos<0||!local&&(group!=hub.session()||!hub.current(SpaceFile.this)))throw new IOException();
                if(local&&SpaceAuto.isFile(uri)&&!SpaceAuto.accessible(hub,SpaceFile.this))throw new IOException();
                if(len==0)return 0;
                if(size>=0&&pos>=size)return -1;
                long start=pos-pos%BLOCK;
                byte[] page=ranges.get(start);
                if(page==null){
                    page=hub.read(SpaceFile.this,start,(int)(size<0?BLOCK:Math.min(BLOCK,size-start)));
                    if(closed||!local&&(group!=hub.session()||!hub.current(SpaceFile.this)))throw new IOException();
                    ranges.put(start,page);
                }
                int first=(int)(pos-start);
                if(first>=page.length)return -1;
                int count=Math.min(len,page.length-first);
                System.arraycopy(page,first,buf,off,count);
                return count;
            }
            public void close(){closed=true;}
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
