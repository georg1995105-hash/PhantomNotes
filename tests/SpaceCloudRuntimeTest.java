package pro.veor.notes;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

public final class SpaceCloudRuntimeTest {
    private static void yes(boolean condition,String message){if(!condition)throw new AssertionError(message);}
    private static void writeWindow()throws Exception{
        AtomicBoolean valid=new AtomicBoolean(true),current=new AtomicBoolean(true),within=new AtomicBoolean(true);
        SpaceCloudEngine.requireWriterOriginal(valid::get,current::get,within::get);
        within.set(false);
        try{
            SpaceCloudEngine.requireWriterOriginal(valid::get,current::get,within::get);
            throw new AssertionError("late writer source opened");
        }catch(InterruptedIOException yielded){
            yes(SpaceCloudEngine.softWriterYield(yielded,valid::get,within::get),"soft window was charged as failure");
            valid.set(false);
            yes(!SpaceCloudEngine.softWriterYield(yielded,valid::get,within::get),"revoked lifecycle could continue");
            valid.set(true);
        }
        yes(!SpaceCloudEngine.softWriterYield(new IOException(),valid::get,within::get),"genuine IO error masked");
        current.set(false);
        try{
            SpaceCloudEngine.requireWriterOriginal(valid::get,current::get,within::get);
            throw new AssertionError("changed original opened");
        }catch(IOException changed){
            yes(!SpaceCloudEngine.softWriterYield(changed,valid::get,within::get),"changed file masked by late cutoff");
        }
    }
    public static void main(String[] args)throws Exception{
        writeWindow();
        byte[] s="test-only-fixture-key".getBytes(StandardCharsets.US_ASCII),r=new byte[32];
        Arrays.fill(r,(byte)7);
        String id;
        SpaceCloudRuntime.Profile writer=new SpaceCloudRuntime.Profile("fixture-private","fixture-key",s,r,true,true,4096,"g");
        try(SpaceCloudRuntime.Profile reader=new SpaceCloudRuntime.Profile("fixture-private","other-scope",s,r,false,true,0,"h")){
            id=writer.vaultId;
            yes(id.matches("[0-9a-f]{32}")&&id.equals(reader.vaultId)&&!reader.writer,"profile identity depends on S3 key");
            yes(writer.secret!=s&&reader.recovery!=r,"sensitive caller buffers aliased");
        }
        writer.close();
        yes(Arrays.equals(writer.secret,new byte[s.length])&&Arrays.equals(writer.recovery,new byte[r.length]),"buffers not wiped");
        for(String bad:new String[]{"a","127.0.0.1","bad/path","evil@origin", "a..b"}){
            try(SpaceCloudRuntime.Profile unused=new SpaceCloudRuntime.Profile(bad,"fixture-key",s,r,false,true,0,"h")){
                throw new AssertionError("unscoped bucket accepted");
            }catch(IllegalArgumentException expected){}
        }
        AtomicBoolean valid=new AtomicBoolean(true);
        AtomicInteger stops=new AtomicInteger();
        SpaceCloudRuntime.Cancel running=new SpaceCloudRuntime.Cancel(valid::get);
        running.watch(stops::incrementAndGet);Runnable remove=running.watch(()->stops.addAndGet(100));
        remove.run();valid.set(false);yes(running.isCancelled(),"late generation still valid");
        running.close();running.close();
        yes(stops.get()==1,"stop callback did not run exactly once");
        running.watch(stops::incrementAndGet);
        yes(stops.get()==2,"late watcher not cancelled");
        try{running.throwIfCancelled();throw new AssertionError("cancelled work admitted");}
        catch(java.io.InterruptedIOException expected){}
        try{SpaceCloudRuntime.backend();throw new AssertionError("unregistered backend enabled");}
        catch(java.io.IOException expected){}
        System.out.println("PASS: fixed scope, independent vault ID, wipe, epoch invalidation/cancellation, soft-window recognition, backend fail-closed");
    }
}
