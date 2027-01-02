package pro.veor.notes;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

public final class SpaceSplitInstallerTest {
    public static void main(String[] args)throws Exception{
        // AOSP P, Q and early T check GET_SIGNATURES before collecting the archive
        // certificates, even when the caller asks for modern SigningInfo.
        int modern=android.content.pm.PackageManager.GET_SIGNING_CERTIFICATES;
        int legacy=android.content.pm.PackageManager.GET_SIGNATURES;
        for(int sdk=28;sdk<=37;sdk++){
            int expected=(sdk==28||sdk==29||sdk==33)?modern|legacy:modern;
            if(SpaceSplitInstaller.archiveFlags(sdk)!=expected)throw new AssertionError("Archive flags at "+sdk);
        }
        equal(Arrays.asList("base.apk","split_config.en.apk"),accepted("split_config.en.apk","base.apk","meta.sai_v1.json"));
        equal(Arrays.asList("base.apk"),accepted("base.apk"));
        reject("split_config.en.apk");
        reject("base.apk","nested/split_config.en.apk");
        reject("base.apk","../split.apk");
        reject("base.apk","split.apk","SPLIT.apk");
        reject("base.apk","toc.pb");
        reject("base.apk","nested/toc.pb");
        reject("base.apk","split with space.apk");
        reject("base.apk","empty.apk");
        String[] tooMany=new String[129];
        tooMany[0]="base.apk";
        for(int i=1;i<tooMany.length;i++)tooMany[i]="split"+i+".apk";
        reject(tooMany);
        System.out.println("APKS archive filter: 11 cases passed; Android API 28-37 certificate flag policy PASS");
    }
    private static File zip(String...names)throws IOException{
        File file=File.createTempFile("apks-test-", ".apks");
        try(ZipOutputStream out=new ZipOutputStream(new FileOutputStream(file))){
            for(String name:names){
                out.putNextEntry(new ZipEntry(name));
                if(!"empty.apk".equals(name))out.write(name.getBytes(StandardCharsets.UTF_8));
                out.closeEntry();
            }
        }
        return file;
    }
    @SuppressWarnings("unchecked")
    private static List<String> accepted(String...names)throws Exception{
        File file=zip(names);
        try(ZipFile zip=new ZipFile(file)){
            Method parse=SpaceSplitInstaller.class.getDeclaredMethod("entries",ZipFile.class);
            parse.setAccessible(true);
            List<String> n=new java.util.ArrayList<>();
            for(ZipEntry e:(List<ZipEntry>)parse.invoke(null,zip))n.add(e.getName());
            return n;
        }finally{file.delete();}
    }
    private static void reject(String...names)throws Exception{
        try{accepted(names);throw new AssertionError("Unexpected approval: "+Arrays.toString(names));}
        catch(InvocationTargetException e){
            if(!(e.getCause() instanceof SpaceSplitInstaller.ArchiveException))throw e;
        }
    }
    private static void equal(List<String> expected,List<String> observed){
        if(!expected.equals(observed))throw new AssertionError("Expected "+expected+", got "+observed);
    }
}
