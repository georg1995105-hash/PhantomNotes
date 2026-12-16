package pro.veor.notes;

import java.io.IOException;
import java.util.Arrays;
import java.util.function.BooleanSupplier;
import pro.veor.notes.cloudlab.BundleReadV2;

/** Dormant reader seam. No installed SpaceHub/CloudEngine publishes these rows.
 * Display metadata and generation must come from a separately authorized projection. */
final class SpaceBundleMemberRead implements SpaceCloudCatalog.Read {
    interface Open { BundleReadV2.Session selected(BooleanSupplier live)throws IOException; }
    private final BundleReadV2.Member member;
    private final String token;
    private final BooleanSupplier current,online;
    private final Open open;

    SpaceBundleMemberRead(BundleReadV2.Member member,String generation,BooleanSupplier current,BooleanSupplier online,Open open){
        this.member=member;this.token=generation+"/"+member.token();
        this.current=current;this.online=online;this.open=open;
    }
    public String token(){return token;}
    public boolean current(){return current.getAsBoolean();}
    public boolean online(){return current()&&online.getAsBoolean();}
    private boolean live(){return !Thread.currentThread().isInterrupted()&&online();}
    private void requireLive()throws IOException{
        if(!live())throw new IOException("Archive unavailable");
    }
    public byte[] expectedHash()throws IOException{
        requireLive();
        byte[] hash=member.expectedHash();
        try{requireLive();return hash;}
        catch(IOException denied){Arrays.fill(hash,(byte)0);throw denied;}
    }
    public byte[] read(long offset,int count)throws IOException{
        try(SpaceCloudCatalog.Session s=open()){return s.read(offset,count);}
    }
    public SpaceCloudCatalog.Session open()throws IOException{
        requireLive();
        BundleReadV2.Session session=open.selected(this::live);
        if(session==null)throw new IOException("Archive unavailable");
        try{
            requireLive();
            if(!session.forMember(member))throw new IOException("Invalid bundle route");
            return new SpaceCloudCatalog.Session(){
                public byte[] read(long offset,int count)throws IOException{
                    byte[] data=null;
                    try{
                        requireLive();data=session.read(offset,count);requireLive();return data;
                    }catch(IOException|RuntimeException fail){
                        if(data!=null)Arrays.fill(data,(byte)0);
                        session.close();throw fail;
                    }
                }
                public void close(){session.close();}
            };
        }catch(IOException|RuntimeException fail){session.close();throw fail;}
    }
}
