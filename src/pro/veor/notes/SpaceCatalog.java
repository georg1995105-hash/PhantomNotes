package pro.veor.notes;

import java.io.*;
import java.util.*;
import java.util.zip.*;

final class SpaceCatalog {
    private static final java.util.regex.Pattern FILE_ID=java.util.regex.Pattern.compile("[a-zA-Z0-9_-]{1,128}");
    final String device,name,version;
    final boolean hasTrash;
    final List<SpaceFile> items;
    final Map<String,SpaceFile> index=new LinkedHashMap<>();
    SpaceCatalog(String device,String name,String version,List<SpaceFile> entries){
        this.device=device;this.name=name;this.version=version;
        boolean any=false;
        for(SpaceFile f:entries){index.put(f.id,f);if(!f.binStamp.isEmpty())any=true;}
        hasTrash=any;
        items=new ArrayList<>(index.values());
    }
    boolean contains(SpaceFile f){
        SpaceFile old=index.get(f.id);
        return old!=null && Objects.equals(old.uri,f.uri) && f.path.equals(old.path)
            && f.mime.equals(old.mime) && f.name.equals(old.name) && old.date==f.date && old.size==f.size;
    }
    boolean same(List<SpaceFile> list){
        if(list.size()!=items.size())return false;
        for(SpaceFile f:list)if(!contains(f))return false;
        return true;
    }
    static String field(DataInputStream in,int max)throws IOException{
        String s=in.readUTF();
        if(s.isEmpty()||s.length()>max||s.indexOf('\0')!=-1)throw new IOException();
        return s;
    }
    static String id(DataInputStream in)throws IOException{
        String s=field(in,32);
        if(!s.matches("[a-f0-9]{32}"))throw new IOException();
        return s;
    }
    static void write(DataOutputStream out,SpaceFile f)throws IOException{
        out.writeUTF(f.id);out.writeUTF(f.name);out.writeUTF(f.path);out.writeUTF(f.mime);
        out.writeLong(f.size);out.writeLong(f.date);out.writeUTF(f.binStamp);
    }
    static SpaceFile read(DataInputStream in,String peer)throws IOException{
        String id=field(in,128),name=field(in,512),path=field(in,2048),mime=field(in,256);
        long size=in.readLong(),date=in.readLong();String stamp=in.readUTF();
        if(!stamp.isEmpty()&&!stamp.matches("[a-f0-9]{32}"))throw new IOException();
        if(!FILE_ID.matcher(id).matches()||size< -1||date<0)throw new IOException();
        return new SpaceFile(id,peer,SpaceFiles.displayName(name),SpaceFiles.mime(mime,name),path,size,date,null,false).stamped(stamp);
    }
    byte[] page(int start)throws IOException{
        if(start<0||start>items.size())throw new IOException();
        ByteArrayOutputStream data=new ByteArrayOutputStream();
        try(DataOutputStream out=new DataOutputStream(new DeflaterOutputStream(data))){
            out.writeByte(3);out.writeUTF(version);out.writeInt(start);out.writeInt(items.size());
            for(int i=start;i<items.size()&&out.size()<190000;i++){
                out.writeBoolean(true);write(out,items.get(i));
            }
            out.writeBoolean(false);
        }
        return data.toByteArray();
    }
    static class Transfer {
        final String version,name;
        final List<SpaceFile> items=new ArrayList<>();
        int count=-1,chars;
        Transfer(String version,String name){this.version=version;this.name=name;}
        boolean append(String peer,DataInputStream in)throws IOException{
            int from=in.readInt(),total=in.readInt();
            if(from>=0&&from<items.size()&&total==count)return false;
            if(from!=items.size()||total<0||total>50000||count>=0&&count!=total)throw new IOException();
            count=total;
            while(in.readBoolean()){
                SpaceFile f=read(in,peer);
                chars+=f.name.length()+f.path.length()+f.mime.length()+f.id.length();
                if(chars>16000000||items.size()>=total)throw new IOException();
                items.add(f);
            }
            if(items.size()==from&&from!=total)throw new IOException();
            return items.size()==total;
        }
    }
}
