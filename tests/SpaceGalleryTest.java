package pro.veor.notes;

import java.io.*;
import java.util.*;
import static pro.veor.notes.SpaceUiCatalog.*;

public final class SpaceGalleryTest {
    private static SpaceFile at(String device,String id,String name,long date){
        return new SpaceFile(id,device,name,"application/octet-stream","Pictures",548,date,null,true);
    }
    private static List<String> ids(Map<String,SpaceFile> selected){
        List<String> ids=new ArrayList<>();
        for(SpaceFile f:selected.values())ids.add(f.id);
        return ids;
    }
    private static SpaceFile item(String device,String id,String name,String mime,String path,long size,long date){
        return new SpaceFile(id,device,name,mime,path,size,date,null,true);
    }
    private static List<String> order(List<SpaceFile> rows,int sort){
        List<String> result=new ArrayList<>();
        for(SpaceFile f:new SpaceUiCatalog(rows,null,0,ALL,null,null,"",sort).files)result.add(f.id);
        return result;
    }
    private static void sorting(){
        Locale current=Locale.getDefault();
        Locale.setDefault(new Locale("ru","RU"));
        try{
            String generic="application/octet-stream";
            List<SpaceFile> rows=Arrays.asList(
                item("a","10","Файл 10.txt",generic,"Уровень 10",9,8),
                item("a","2","Файл 2.txt",generic,"Уровень 2",9,6),
                item("a","02","Файл 02.txt",generic,"Уровень 02",0,7),
                item("a","9999","Файл 999999999999999999999999999999999999999999.txt",generic,"Уровень 9999",1,0),
                item("b","unknown","Файл ٢.txt",generic,"Уровень ٢",-1,0));
            assert order(rows,2).equals(Arrays.asList("2","unknown","02","10","9999")):order(rows,2);
            assert order(rows,3).equals(Arrays.asList("2","10","9999","02","unknown")):order(rows,3);
            assert order(rows,4).equals(Arrays.asList("02","9999","2","10","unknown")):order(rows,4);
            assert order(rows,0).equals(Arrays.asList("10","02","2","unknown","9999")):order(rows,0);
            assert order(rows,1).equals(Arrays.asList("2","02","10","unknown","9999")):order(rows,1);
            List<SpaceFile> shuffled=new ArrayList<>(rows);Collections.shuffle(shuffled,new Random(902));
            for(int sort=0;sort<=4;sort++)assert order(rows,sort).equals(order(shuffled,sort));
            SpaceUiCatalog folders=new SpaceUiCatalog(shuffled,null,0,FOLDERS,null,null,"",2);
            assert folders.folders.get(0).path.equals("Уровень 2")&&folders.folders.get(3).path.equals("Уровень 10");
            assert folders.folders.size()==rows.size();
            List<SpaceFile> before=Arrays.asList(at("a","upper","Ёжик",1),at("a","lower","ёжик",9),at("a","next","Жук",2));
            List<SpaceFile> changed=Arrays.asList(at("a","upper","Ёжик",100),at("a","lower","ёжик",2),at("a","next","Жук",2));
            assert order(before,2).equals(order(changed,2)):order(changed,2);
            assert order(before,2).get(2).equals("next"):order(before,2);
            for(String suffix:new String[]{"JPG","MP4","FLAC"}){
                int expected=suffix.equals("JPG")?PHOTO:suffix.equals("MP4")?VIDEO:AUDIO;
                assert kind(item("a","1","file."+suffix,"text/plain","",1,1))==expected:suffix;
            }
            assert kind(item("a","1","document.unknown","text/plain","",1,1))==DOCUMENT;
            assert kind(item("a","1","app.apks","text/plain","",1,1))==APP;
            assert kind(item("a","1","app.apk","application/zip","",1,1))==APP;
            assert xhtml(item("a","1","page.XHTML","text/plain","",1,1));
            assert xhtml(item("a","1","page.xml","application/xhtml+xml","",1,1));
            assert !xhtml(item("a","1","page.HTML","application/xhtml+xml","",1,1));
            assert !xhtml(item("a","1","page.htm","text/html","",1,1));
            assert !xhtml(item("a","1","page.html","text/plain","",1,1));
        }finally{Locale.setDefault(current);}
    }
    public static void main(String[] args)throws Exception{
        sorting();
        assert touchListIconDp(405,405)==48&&touchListIconDp(405,855)==48;
        assert touchListIconDp(746,746)==52&&touchListIconDp(746,1120)==52;
        assert touchListIconDp(746,500)==48;
        for(int w:new int[]{274,308,342,360,368,404,442})assert mediaColumns(412,w,false,0)==2;
        for(int w:new int[]{510,600,740})assert mediaColumns(412,w,false,0)==3;
        for(int p:new int[]{2,3,4})assert mediaColumns(390,368,false,p)==p;
        assert mediaColumns(412,368,false,-1)==2;
        for(int p:new int[]{0,2,3,4}){
            assert mediaColumns(600,499,false,p)==3;
            assert mediaColumns(600,540,false,p)==4;
            assert mediaColumns(600,800,false,p)==4;
            assert mediaColumns(600,840,false,p)==5;
            assert mediaColumns(600,1220,false,p)==5;
            assert mediaColumns(412,705,true,p)==4;
            assert mediaColumns(720,1064,true,p)==5;
            assert mediaColumns(720,580,true,p)==4;
        }
        List<SpaceFile> files=new ArrayList<>();
        for(int i=0;i<200;i++)files.add(at("a","i"+i,"frame"+i+".png",i));
        Map<String,SpaceFile> old=new LinkedHashMap<>(),selected=new LinkedHashMap<>();
        old.put(versionKey(files.get(1)),files.get(1));
        old.put(versionKey(files.get(7)),files.get(7));
        assert !selectRange(files,5,9,old,selected);
        assert ids(selected).equals(Arrays.asList("i1","i7","i5","i6","i8","i9"));
        assert !selectRange(files,5,6,old,selected);
        assert ids(selected).equals(Arrays.asList("i1","i7","i5","i6"));
        assert !selectRange(files,5,3,old,selected);
        assert ids(selected).equals(Arrays.asList("i1","i7","i5","i4","i3"));
        assert selectRange(files,5,190,old,selected)&&selected.size()==SELECTION_LIMIT;
        assert !selectRange(files,5,5,old,selected);
        SpaceFile anchor=files.get(5);
        assert selected.containsKey(versionKey(anchor.available(false)));
        assert !selected.containsKey(versionKey(at("b","i5","frame5.png",5)));
        assert !selected.containsKey(versionKey(at("a","i5","frame5.png",6)));
        assert !selected.containsKey(versionKey(at("a","i5","other.png",5)));
        assert !selected.containsKey(versionKey(anchor.stamped("bin")));
        Collections.reverse(files);
        files.add(0,at("a","new","new.jpg",201));
        assert !selected.containsKey(versionKey(files.get(5)));
        assert selected.get(versionKey(anchor))==anchor;
        files.add(at("b","p","presentation.pdf",200));
        files.add(at("b","v","clip.mp4",9));
        SpaceUiCatalog gallery=new SpaceUiCatalog(files,null,0,PHOTO,null,null,"",0);
        assert gallery.count()==201&&gallery.files.get(0).id.equals("new");
        SpaceUiCatalog latest=new SpaceUiCatalog(files,null,0,HOME,null,null,"",0,TYPES,3,false);
        assert latest.files.size()==8&&latest.files.get(1).id.equals("p");
        assert latest.categoryRows==4;
        // A newly decoded snapshot should not re-create the grid or reset its position.
        List<SpaceFile> rescanned=new ArrayList<>();
        for(SpaceFile f:files)rescanned.add(at(f.device,f.id,f.name,f.date).available(false));
        Collections.reverse(rescanned);
        SpaceUiCatalog unchanged=new SpaceUiCatalog(rescanned,null,0,PHOTO,null,null,"",0);
        assert unchanged.sameRows(gallery);
        assert !unchanged.sameRows(latest);
        rescanned.add(at("a","newer","extra.jpg",202));
        SpaceUiCatalog updated=new SpaceUiCatalog(rescanned,null,0,PHOTO,null,null,"",0);
        assert !updated.sameRows(gallery)&&updated.anchor(gallery,117)==118;
        assert updated.rowId(118)==gallery.rowId(117)&&updated.rowId(117)!=gallery.rowId(117);
        assert updated.anchor(gallery,-1)==-1;
        rescanned.remove(rescanned.size()-1);
        rescanned.add(at("b","new","new.jpg",201));
        SpaceUiCatalog otherDevice=new SpaceUiCatalog(rescanned,null,0,PHOTO,null,null,"",0);
        assert otherDevice.anchor(updated,1)==0;
        rescanned.remove(rescanned.size()-1);
        rescanned.set(0,at("b","v","renamed.mp4",9));
        SpaceUiCatalog videos=new SpaceUiCatalog(files,null,0,VIDEO,null,null,"",0);
        assert !new SpaceUiCatalog(rescanned,null,0,VIDEO,null,null,"",0).sameRows(videos);
        assert new SpaceUiCatalog(rescanned,null,0,PHOTO,null,null,"",0).sameRows(gallery);
        assert !new SpaceUiCatalog(files,null,0,HOME,null,null,"",0,TYPES,6,false).sameRows(latest);
        SpaceUiCatalog restoredHome=new SpaceUiCatalog(files,null,0,HOME,null,null,"",0,TYPES,3,false,true);
        SpaceUiCatalog restoredFolded=new SpaceUiCatalog(files,null,0,HOME,null,null,"",0,TYPES,3,true,true);
        assert restoredHome.files.size()==files.size()&&restoredFolded.files.size()==files.size();
        assert restoredHome.block(0).tiles.length==TYPES.length&&restoredFolded.block(0).group!=null;
        assert restoredHome.count()==restoredFolded.count()+1;
        assert restoredHome.counts[PHOTO]==restoredFolded.counts[PHOTO];
        assert restoredHome.anchor(restoredFolded,0)==1;
        SpaceUiCatalog folded=new SpaceUiCatalog(files,null,0,HOME,null,null,"",0,TYPES,3,true);
        assert folded.categoryRows==0&&folded.files.size()==8&&folded.count()==8;
        assert folded.block(0).tiles==null&&latest.block(0).tiles.length==TYPES.length;
        assert categoryGridColumns(340,1f,false,false)==4;
        assert categoryGridColumns(432,1f,false,false)==4;
        assert categoryGridColumns(302,1f,false,false)==4;
        assert categoryGridColumns(280,1f,false,false)==3;
        assert categoryGridColumns(340,1.3f,false,false)==3;
        assert categoryGridColumns(590,1f,true,false)==5;
        assert categoryGridColumns(700,1f,false,true)==5;
        int phone=categoryGridColumns(340,1f,false,false);
        int last=categoryMove(7,TYPES.length,phone,0,1);
        assert last==9&&categoryMove(last,TYPES.length,phone,0,1)==-1;
        assert categoryMove(last,TYPES.length,phone,-1,0)==8;
        assert kind(at("a","a","bundle.apks",1))==APP&&kind(at("a","a","bundle.apk",1))==APP;
        System.out.println("Space gallery: auto and manual media columns, phone/tablet/TV breakpoints, range reversal, shrink, no-op refresh, stable scroll anchor, stable selection across catalog changes, recent and category order passed");
    }
}
