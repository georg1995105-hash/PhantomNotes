package pro.veor.notes;

import static pro.veor.notes.SpaceUiCatalog.*;

import android.content.Context;
import java.io.*;
import java.lang.reflect.Field;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.BooleanSupplier;

final class SpaceHubCheck {
    private static final String PENDING="00000000000000000000000000000000";
    private static final int COUNT=5000;
    private static final SpaceHub hub=SpaceHub.get(new Context());
    private static final SpaceWire.Link direct=new SpaceWire.Link();
    private static final String peer=SpaceCode.id();

    static void check(boolean ok,String message){
        if(!ok)throw new AssertionError(message);
    }
    static void await(BooleanSupplier done,String message)throws Exception{
        long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(5);
        while(!done.getAsBoolean()){
            check(System.nanoTime()<deadline,message);
            Thread.sleep(5);
        }
    }
    static Field field(String name)throws Exception{
        Field f=SpaceHub.class.getDeclaredField(name);
        f.setAccessible(true);
        return f;
    }
    static void drain()throws Exception{
        ThreadPoolExecutor sender=(ThreadPoolExecutor)field("senders").get(hub);
        await(()->sender.getTaskCount()==sender.getCompletedTaskCount(),"senders stalled");
    }
    static SpaceCatalog make(String name){
        List<SpaceFile> files=new ArrayList<>();
        for(int i=0;i<COUNT;i++)files.add(new SpaceFile(SpaceCode.id(),peer,"f"+i,"text/plain","dir",100,1,null,false));
        return new SpaceCatalog(peer,name,SpaceCode.id(),files);
    }
    static void greet(SpaceWire.Link l,SpaceCatalog c)throws Exception{
        ByteArrayOutputStream data=new ByteArrayOutputStream();
        DataOutputStream d=new DataOutputStream(data);
        d.writeByte(1);d.writeUTF(c.device);d.writeUTF(c.name);d.writeUTF(c.version);
        hub.message(l,data.toByteArray());
        drain();
    }
    static void page(SpaceWire.Link l,SpaceCatalog c,int offset)throws Exception{
        ByteArrayOutputStream data=new ByteArrayOutputStream();
        data.write(3);data.write(c.page(offset));
        hub.message(l,data.toByteArray());
        drain();
    }
    static int count(SpaceWire.Link l,int type){
        synchronized(l.sent){return (int)l.sent.stream().filter(m->m[0]==type).count();}
    }
    static DataInputStream take(SpaceWire.Link l,int type)throws Exception{
        await(()->count(l,type)>0,"missing message type "+type);
        synchronized(l.sent){
            for(byte[] packet:l.sent)if(packet[0]==type){
                l.sent.remove(packet);
                return new DataInputStream(new ByteArrayInputStream(packet,1,packet.length-1));
            }
        }
        throw new AssertionError("missing message");
    }
    static String helloVersion()throws Exception{
        DataInputStream in=take(direct,1);
        in.readUTF();in.readUTF();return in.readUTF();
    }
    static int requested(SpaceCatalog c)throws Exception{
        DataInputStream in=take(direct,2);
        check(c.version.equals(in.readUTF()),"request for stale version");
        return in.readInt();
    }
    static void deliver(SpaceCatalog c)throws Exception{
        while(hub.lookup(peer,c.items.get(0).id)==null)page(direct,c,requested(c));
        check(hub.files().size()==COUNT,"incomplete catalog");
    }
    static void coldStart(SpaceCatalog a)throws Exception{
        field("ready").setBoolean(hub,false);
        hub.hello(direct);
        check(PENDING.equals(helloVersion()),"published empty catalog while scanning");
        hub.scan();
        ((ExecutorService)field("scans").get(hub)).submit(()->{}).get(5,TimeUnit.SECONDS);
        check(field("ready").getBoolean(hub),"scan incomplete");
        greet(direct,a);
        check(!PENDING.equals(helloVersion()),"scan finished before remote HELLO but never announced");
        System.out.println("OK cold start");
    }
    static void catalogs(SpaceCatalog a)throws Exception{
        greet(direct,a);
        check(count(direct,2)==1&&requested(a)==0,"duplicate HELLO restarted transfer");
        page(direct,a,0);
        page(direct,a,0);
        check(count(direct,2)==1,"duplicated page restarted transfer");
        deliver(a);
        SpaceCatalog b=make("B"),c=make("C");
        greet(direct,b);
        page(direct,b,requested(b));
        int late=requested(b);
        greet(direct,c);
        page(direct,b,late);
        check(hub.lookup(peer,a.items.get(0).id)!=null,"lost A before C completed");
        deliver(c);
        check(hub.lookup(peer,a.items.get(0).id)==null,"A not replaced");
        greet(direct,b);
        requested(b);
        greet(direct,c);
        check(hub.status().isEmpty(),"stale transfer after re-announcing current catalog");
        System.out.println("OK duplicate greetings, duplicate pages, late pages and snapshot replacement");
    }
    static void answer(SpaceWire.Link l,long id,int value)throws Exception{
        ByteArrayOutputStream bytes=new ByteArrayOutputStream();
        DataOutputStream out=new DataOutputStream(bytes);
        out.writeByte(5);out.writeLong(id);out.writeBoolean(true);out.writeByte(value);
        hub.message(l,bytes.toByteArray());
    }
    static void fallback()throws Exception{
        SpaceWire.Link relay=new SpaceWire.Link();relay.direct=false;
        greet(relay,make("old name"));
        check("C".equals(hub.devices().get(peer)),"late relay greeting replaced current name");
        SpaceFile file=hub.files().get(0);
        FutureTask<byte[]> response=new FutureTask<>(()->hub.read(file,0,1));
        new Thread(response).start();
        long first=take(direct,4).readLong();
        direct.active=false;hub.lost(direct);
        long retry=take(relay,4).readLong();
        drain(); // The catalog request runs on the sender pool, independently of the block retry.
        check(hub.online(peer)&&count(relay,2)==1,"failed to resume over relay");
        answer(direct,first,1);
        answer(direct,retry,2);
        answer(relay,retry,3);
        check(Arrays.equals(response.get(5,TimeUnit.SECONDS),new byte[]{3}),"accepted late reply on lost link");
        relay.active=false;hub.lost(relay);
        check(!hub.online(peer)&&hub.status().isEmpty(),"stale transfer after disconnect");
        check(hub.files().size()==COUNT&&!hub.files().get(0).online,"offline snapshot missing");
        System.out.println("OK direct loss, relay retry, obsolete answers ignored and offline snapshot");
    }
    static void homeCategories(List<SpaceFile> items){
        check("APK".equals(TITLES[APP]),"APK category title");
        int[] all=visibleTypes(Collections.emptySet());
        check(Arrays.equals(all,new int[]{PHOTO,VIDEO,APP,ARCHIVE,PDF,MARKDOWN,HTML,DOCUMENT,AUDIO,OTHER}),
                "default category order");
        // Settings from earlier releases store numeric IDs, including manually hidden APK and PDF.
        int[] hidden=visibleTypes(new HashSet<>(Arrays.asList("5","9")));
        check(Arrays.equals(hidden,new int[]{PHOTO,VIDEO,ARCHIVE,MARKDOWN,HTML,DOCUMENT,AUDIO,OTHER}),
                "retain previously hidden categories");
        for(int[] visible:new int[][]{all,hidden,new int[0]}){
            for(int columns:new int[]{2,3,4,6})for(boolean folded:new boolean[]{false,true}){
                SpaceUiCatalog home=new SpaceUiCatalog(items,null,0,HOME,null,null,"",1,visible,columns,folded);
                int cards=folded?0:visible.length;
                int rows=(cards+columns-1)/columns;
                // One logical category block, full ordered set; collapsed means no cards.
                int blocks=cards==0?0:1;
                check(home.categoryRows==rows&&home.count()==blocks+8&&home.recent,"recent files follow category block");
                for(int i=0;i<cards;i++){
                    Tile[] tiles=home.block(0).tiles;
                    check(tiles!=null&&tiles.length==cards
                            &&Integer.valueOf(visible[i]).equals(tiles[i].heading),"home card "+i);
                }
                for(int i=0;i<8;i++){
                    int row=blocks+i;
                    check(home.block(row).item(row)==items.get(items.size()-1-i),"newest first below cards");
                }
            }
        }
    }
    static void categories(){
        String[] extensions={"APK","apks","ZIP","MD","pdf","HtM","html","mp3","jpg","mp4","odt","xyz"};
        int[] types={APP,APP,ARCHIVE,MARKDOWN,PDF,HTML,HTML,AUDIO,PHOTO,VIDEO,DOCUMENT,OTHER};
        List<SpaceFile> items=new ArrayList<>();
        for(int i=0;i<types.length;i++){
            String name="item."+extensions[i];
            SpaceFile f=new SpaceFile("f"+i,peer,name,i<2?"application/zip":"application/octet-stream","dir",80-i,100+i,null,true);
            check(kind(f)==types[i],name);
            items.add(f);
        }
        homeCategories(items);
        for(int type:new int[]{PHOTO,VIDEO,APP,ARCHIVE,PDF,MARKDOWN,HTML,DOCUMENT,AUDIO,OTHER}){
            SpaceUiCatalog screen=new SpaceUiCatalog(items,null,0,type,null,null,"",0);
            List<SpaceFile> expected=new ArrayList<>();
            for(int i=items.size()-1;i>=0;i--)if(types[i]==type)expected.add(items.get(i));
            check(screen.files.equals(expected),"only matching files newest first: "+TITLES[type]);
        }
        List<SpaceFile> nested=new ArrayList<>(items);
        nested.add(new SpaceFile("nested",peer,"child.apk","application/zip","dir/sub",23,200,null,true));
        SpaceUiCatalog root=new SpaceUiCatalog(nested,null,0,FOLDERS,null,null,"",0);
        SpaceUiCatalog dir=new SpaceUiCatalog(nested,null,0,FOLDERS,peer,"dir","",0);
        SpaceUiCatalog sub=new SpaceUiCatalog(nested,null,0,FOLDERS,peer,"dir/sub","",0);
        check(root.folders.size()==1&&root.files.isEmpty()&&root.folders.get(0).count==nested.size(),"root folder");
        check(dir.folders.size()==1&&dir.files.size()==items.size()&&dir.folders.get(0).path.equals("dir/sub"),"enter parent");
        check(sub.folders.isEmpty()&&sub.files.size()==1&&sub.files.get(0).name.equals("child.apk"),"enter child");
        int[] shown=visibleTypes(java.util.Collections.singleton(String.valueOf(HTML)));
        SpaceUiCatalog home=new SpaceUiCatalog(items,null,0,HOME,null,null,"",0,shown);
        check(home.types.length==TYPES.length-1&&home.files.size()==8&&home.files.get(0)==items.get(11)
                &&home.counts[APP]==2,"category visibility and recent files");
        for(int t:shown)check(t!=HTML,"hidden category");
        SpaceUiCatalog search=new SpaceUiCatalog(items,null,0,ALL,null,null,".htm",0);
        check(search.files.size()==2&&search.files.get(0)==items.get(6),"hidden files still searchable, newest first");
        SpaceUiCatalog apps=new SpaceUiCatalog(items,null,0,APP,null,null,"",3);
        check(!apps.home&&apps.count()==2&&apps.files.get(0)==items.get(0),"separate APK list, largest first");
        SpaceTrash trash=new SpaceTrash(new android.content.SharedPreferences());
        SpaceFile photo=items.get(8);
        SpaceCatalog localOnly=new SpaceCatalog(peer,"local only","",Collections.singletonList(photo));
        SpaceCatalog excluded=new SpaceCatalog(peer,"excluded","",Collections.emptyList());
        check(!trash.hasIn(localOnly),"empty local bin is hidden");
        trash.change(photo,true);
        check(trash.hasIn(localOnly)&&trash.hasIn(localOnly),"local-only bin is visible and cache stable");
        check(!trash.hasIn(excluded)&&trash.hasIn(localOnly),"catalogue change invalidates bin availability");
        String original=trash.stamp(photo);
        SpaceFile changed=new SpaceFile(photo.id,peer,photo.name,photo.mime,photo.path,photo.size,photo.date+100,null,true);
        check(trash.canPurge(photo,original)&&!trash.canPurge(changed,original),"purge checks precise timestamp");
        for(boolean legacy:new boolean[]{false,true}){
            String row=original+":"+(legacy?"":photo.date+":")+photo.id;
            SpaceTrash loaded=new SpaceTrash(new android.content.SharedPreferences(){
                public Set<String> getStringSet(String k,Set<String> def){return Collections.singleton(row);}
            });
            check(loaded.stamp(photo).equals(original)&&loaded.canPurge(photo,original)!=legacy,"bin reload");
        }
        trash.change(photo,false);
        check(!trash.hasIn(localOnly),"restoring last local item invalidates the bin cache");
        trash.change(photo,true);
        check(trash.hasIn(localOnly),"moving again updates bin visibility");
        check(!trash.canPurge(photo,original),"stale bin nonce");
        SpaceFile first=new SpaceFile(photo.id,peer,photo.name,photo.mime,photo.path,photo.size,photo.date,
            android.net.Uri.fromParts("space-auto","primary:DCIM/p.jpg","old"),true);
        SpaceFile replaced=new SpaceFile(photo.id,peer,photo.name,photo.mime,photo.path,photo.size,photo.date,
            android.net.Uri.fromParts("space-auto","primary:DCIM/p.jpg","new"),true);
        trash.change(first,true);
        check(trash.canPurge(first,trash.stamp(first))&&!trash.canPurge(replaced,trash.stamp(first)),"changed file identity");
        System.out.println("OK categories, hidden cards, search, ordering and bin version");
    }
    public static void main(String[] args){
        try{
            hub.prefs.edit().putString("code",SpaceCode.fresh()).putBoolean("on",true).apply();
            SpaceCatalog a=make("A");
            categories();
            coldStart(a);catalogs(a);fallback();
            System.exit(0);
        }catch(Throwable failure){failure.printStackTrace();System.exit(1);}
    }
}
