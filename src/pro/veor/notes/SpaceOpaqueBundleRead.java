package pro.veor.notes;

import java.io.IOException;
import java.util.Arrays;
import java.util.function.BooleanSupplier;
import pro.veor.notes.cloudlab.BundleOpaqueTableV3;

/** Dormant verified V3 member → existing Android source seam. No raw display
 * metadata or route parameters can be supplied by callers. */
final class SpaceOpaqueBundleRead implements SpaceCloudCatalog.Read {
    interface Open { BundleOpaqueTableV3.Session selected(BooleanSupplier lease)throws IOException; }
    private final BundleOpaqueTableV3.Member member;
    private final String token;
    private final BooleanSupplier attached,online;
    private final Open factory;

    private SpaceOpaqueBundleRead(BundleOpaqueTableV3.Member member,String generation,BooleanSupplier attached,BooleanSupplier online,Open factory){
        this.member=member;token=generation+"/"+member.token();this.attached=attached;this.online=online;this.factory=factory;
    }
    static SpaceFile row(BundleOpaqueTableV3.Member member,String generation,BooleanSupplier attached,BooleanSupplier online,Open factory)
                         throws IOException{
        SpaceOpaqueBundleRead source=new SpaceOpaqueBundleRead(member,generation,attached,online,factory);
        if(!source.current())throw new IOException("Archive unavailable");
        return SpaceFile.cloud(member.id(),member.author(),member.name(),member.mime(),member.path(),member.size(),member.modified(),false,source);
    }
    public String token(){return token;}
    public boolean current(){return attached.getAsBoolean()&&member.current();}
    public boolean online(){return current()&&online.getAsBoolean();}
    private boolean live(){return !Thread.currentThread().isInterrupted()&&online();}
    private void requireLive()throws IOException{if(!live())throw new IOException("Archive unavailable");}
    public byte[] expectedHash()throws IOException{
        requireLive();byte[] hash=member.expectedHash();
        try{requireLive();return hash;}catch(IOException denied){Arrays.fill(hash,(byte)0);throw denied;}
    }
    public byte[] read(long offset,int count)throws IOException{
        try(SpaceCloudCatalog.Session s=open()){return s.read(offset,count);}
    }
    public SpaceCloudCatalog.Session open()throws IOException{
        requireLive();BundleOpaqueTableV3.Session exact=factory.selected(this::live);
        if(exact==null)throw new IOException("Archive unavailable");
        try{
            requireLive();
            if(!exact.forMember(member))throw new IOException("Invalid opaque member route");
            return new SpaceCloudCatalog.Session(){
                public byte[] read(long offset,int count)throws IOException{
                    byte[] data=null;
                    try{requireLive();data=exact.read(offset,count);requireLive();return data;}
                    catch(IOException|RuntimeException denied){if(data!=null)Arrays.fill(data,(byte)0);exact.close();throw denied;}
                }
                public void close(){exact.close();}
            };
        }catch(IOException|RuntimeException denied){exact.close();throw denied;}
    }
}
