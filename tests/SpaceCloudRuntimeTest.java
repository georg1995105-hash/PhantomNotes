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
    private static void routeBoundary(){
        AtomicInteger checks=new AtomicInteger(),extra=new AtomicInteger();
        AtomicBoolean valid=new AtomicBoolean(true),eligible=new AtomicBoolean(true);
        java.util.function.BooleanSupplier route=()->{checks.incrementAndGet();return valid.get();};
        java.util.function.BooleanSupplier fallback=()->{extra.incrementAndGet();return valid.get();};
        for(boolean unmetered:new boolean[]{false,true}){
            checks.set(0);extra.set(0);valid.set(true);
            SpaceCloudRuntime.Cancel job=new SpaceCloudRuntime.Cancel(eligible::get,p->{},null,unmetered,route);
            yes(job.writerAllowed(unmetered,()->true,fallback)&&checks.get()==1&&extra.get()==0,"duplicate or missing route");
            yes(!job.writerAllowed(unmetered,()->{valid.set(false);return true;},fallback)&&checks.get()==2,"stale final route");
            yes(!job.getAsBoolean()&&checks.get()==3,"normal cancel lost route guard");
            valid.set(true);
            yes(job.writerAllowed(!unmetered,()->true,fallback)&&checks.get()==4&&extra.get()==1,"mismatch discarded a guard");
            yes(!job.writerAllowed(!unmetered,()->true,()->false),"new metering policy ignored");
            valid.set(false);
            yes(!job.writerAllowed(!unmetered,()->true,()->true),"original metering policy ignored");
            valid.set(true);eligible.set(false);
            yes(!job.writerAllowed(unmetered,()->true,fallback),"revoked profile allowed");
            eligible.set(true);
            yes(!job.writerAllowed(unmetered,()->false,fallback),"revoked writer allowed");
            yes(!job.writerAllowed(unmetered,()->{job.close();return true;},fallback),"cancel during permission check lost");
            yes(!job.writerAllowed(unmetered,()->true,fallback),"closed job allowed");
        }
        SpaceCloudRuntime.Cancel plain=new SpaceCloudRuntime.Cancel(eligible::get);
        valid.set(false);
        yes(!plain.writerAllowed(true,()->true,fallback),"plain cancel bypassed writer network guard");
        valid.set(true);
        yes(plain.writerAllowed(false,()->true,fallback),"plain compatible route blocked");
        plain.close();
        yes(!plain.writerAllowed(false,()->true,fallback),"plain cancel ignored");
        SpaceCloudRuntime.Cancel old=new SpaceCloudRuntime.Cancel(()->false,p->{},null);
        yes(!old.writerAllowed(false,()->true,fallback),"legacy route guard ignored");
    }
    public static void main(String[] args)throws Exception{
        writeWindow();
        routeBoundary();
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
