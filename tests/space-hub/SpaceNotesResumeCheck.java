package pro.veor.notes;

import android.content.Context;
import android.content.SharedPreferences;
import java.io.*;
import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;

/** Real Notes hub/receiver scheduler and encrypted cache. Android APIs and an already
 * authenticated transport are simulated; no ports, Activity or device required. */
final class SpaceNotesResumeCheck {
    private static final String PEER="bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb";
    private static final String TITLE="Synthetic lifecycle note";
    private static final long ROW=17;
    private static final class TestContext extends Context {
        final File dir;
        final Map<String,SharedPreferences> namespaces=new ConcurrentHashMap<>();
        TestContext(File dir){this.dir=dir;}
        public File getNoBackupFilesDir(){return dir;}
        public SharedPreferences getSharedPreferences(String name,int flags){
            return namespaces.computeIfAbsent(name,x->new SharedPreferences());
        }
    }
    private static void need(boolean yes,String reason){if(!yes)throw new AssertionError(reason);}
    private static Field field(Class<?> kind,String name)throws Exception{
        Field f=kind.getDeclaredField(name);f.setAccessible(true);return f;
    }
    private static void await(BooleanSupplier done,String reason)throws Exception{
        long end=System.nanoTime()+TimeUnit.SECONDS.toNanos(4);
        while(!done.getAsBoolean()){
            need(System.nanoTime()<end,reason);
            Thread.sleep(5);
        }
    }
    private static long pollDelay(SpacePeerNotes receiver,Field next){
        try{
            synchronized(receiver){
                ScheduledFuture<?> pending=(ScheduledFuture<?>)next.get(receiver);
                return pending==null?-1:pending.getDelay(TimeUnit.MILLISECONDS);
            }
        }catch(IllegalAccessException impossible){throw new AssertionError(impossible);}
    }
    private static void greet(SpaceHub hub,SpaceWire.Link link,boolean allowed)throws IOException{
        ByteArrayOutputStream bytes=new ByteArrayOutputStream();
        DataOutputStream out=new DataOutputStream(bytes);
        out.writeByte(1);out.writeUTF(PEER);out.writeUTF("Synthetic phone");
        out.writeUTF("00000000000000000000000000000000"); // no file catalogue in this case
        out.writeByte(4);out.writeBoolean(allowed);out.writeBoolean(allowed);
        hub.message(link,bytes.toByteArray());
    }
    private static final class Source {
        final AtomicInteger catalogues=new AtomicInteger(), bodies=new AtomicInteger();
        volatile int revision=1;
        SpaceWire.Link newRoute(SpaceHub hub){
            SpaceWire.Link link=new SpaceWire.Link();
            link.other=packet->{
                if(packet[0]!=11)return;
                DataInputStream in=new DataInputStream(new ByteArrayInputStream(packet,1,packet.length-1));
                long seq=in.readLong(),id=in.readLong(),cursor=in.readLong(),expected=in.readLong();
                int current=revision;
                need(cursor==0&&in.read()==-1,"Invalid test note request");
                ByteArrayOutputStream bytes=new ByteArrayOutputStream();
                DataOutputStream out=new DataOutputStream(bytes);
                out.writeByte(5);out.writeLong(seq);out.writeBoolean(true);
                if(id==0){
                    catalogues.incrementAndGet();
                    out.writeByte(1);out.writeBoolean(false);
                    out.writeLong(ROW);out.writeLong(current);out.writeUTF(TITLE);
                }else{
                    bodies.incrementAndGet();
                    need(id==ROW&&expected==current,"Wrong body requested after resume");
                    out.writeBoolean(false);out.writeUTF(TITLE);out.writeUTF("test revision "+current);
                }
                hub.message(link,bytes.toByteArray());
            };
            return link;
        }
    }
    private static boolean exact(SpaceHub hub,int revision){
        List<SpacePeerNotes.Note> all=hub.peerNoteCopies();
        if(all.size()!=1)return false;
        SpacePeerNotes.Note row=all.get(0);
        return PEER.equals(row.peer)&&row.id==ROW&&row.revision==revision&&row.persisted
            &&TITLE.equals(row.title)&&("test revision "+revision).equals(row.body);
    }
    public static void main(String[] args){
        try{verify(args);}
        catch(Throwable failure){failure.printStackTrace();System.exit(1);}
        System.exit(0);
    }
    private static void verify(String[] args)throws Exception{
        TestContext context=new TestContext(Files.createTempDirectory(Paths.get(args[0]),"ordinary-resume-").toFile());
        SpaceHub hub=SpaceHub.get(context);
        int starts=SpaceService.starts;
        hub.resumeNoteExchange();
        need(SpaceService.starts==starts&&!hub.enabled(),"Unpaired Activity resume activates exchange");
        hub.change(SpaceCode.fresh());
        String group=hub.code(),ticket=hub.exchangeTicket();
        int groupSession=hub.session();
        Map<String,?> prefs=new HashMap<>(hub.prefs.getAll());
        starts=SpaceService.starts;
        hub.resumeNoteExchange();
        need(SpaceService.starts==starts+1&&prefs.equals(hub.prefs.getAll())&&!hub.notesShared(),
            "Paired resume must ask only the existing service and not grant sharing");
        SharedPreferences settings=context.getSharedPreferences("settings",0);
        starts=SpaceService.starts;
        settings.edit().putBoolean("app_lock",true).commit();
        hub.resumeNoteExchange();
        settings.edit().remove("app_lock").putBoolean("locked",true).commit();
        hub.resumeNoteExchange();
        settings.edit().remove("locked").commit();
        need(SpaceService.starts==starts,"Visible recovery ran through a legacy lock");

        Source source=new Source();
        SpacePeerNotes receiver=(SpacePeerNotes)field(SpaceHub.class,"receivedNotes").get(hub);
        Field next=field(SpacePeerNotes.class,"next");
        SpaceWire.Link first=source.newRoute(hub);
        greet(hub,first,true);
        await(()->exact(hub,1)&&pollDelay(receiver,next)>30000,"No initial committed copy and a long pending periodic poll");
        int catalog=source.catalogues.get(),bodies=source.bodies.get();
        first.stop();hub.lost(first);
        need(!hub.online(PEER)&&exact(hub,1)&&pollDelay(receiver,next)>30000,"Disconnect lost the offline copy or test timing precondition");
        source.revision=2;
        SpaceWire.Link restored=source.newRoute(hub);
        greet(hub,restored,true); // Same consent/capability flags, the right authenticated peer, new route.
        await(()->exact(hub,2)&&pollDelay(receiver,next)>30000,"New authenticated route waited for the dormant 45s poll");
        need(source.catalogues.get()==catalog+2&&source.bodies.get()==bodies+1,"Reconnection duplicated a download or skipped authoritatively rechecking");
        need(group.equals(hub.code())&&ticket.equals(hub.exchangeTicket())&&groupSession==hub.session()&&!hub.notesShared(),
            "Resume changed the established pairing or opened sharing of this device's notes");
        catalog=source.catalogues.get();bodies=source.bodies.get();
        greet(hub,restored,true); // Repeat hello on the same live route is not a resume event.
        need(pollDelay(receiver,next)>30000&&source.catalogues.get()==catalog&&source.bodies.get()==bodies,
            "An ordinary repeated hello churned the queue");
        source.revision=3;starts=SpaceService.starts;
        hub.resumeNoteExchange();
        await(()->exact(hub,3)&&pollDelay(receiver,next)>30000,"Foreground wake did not resync the active route before the long poll");
        need(SpaceService.starts==starts+1&&source.catalogues.get()==catalog+2&&source.bodies.get()==bodies+1,
            "Visible wake failed to restore the single scoped snapshot");
        greet(hub,restored,false);
        need(hub.peerNoteCopy(PEER,ROW)==null&&!hub.peerAllowsNoteCopies(PEER),"Resumed peer withdrawal failed to revoke the copy");
        need(hub.exchange(false),"Fixture could not persist explicit OFF");
        starts=SpaceService.starts;
        hub.resumeNoteExchange();greet(hub,source.newRoute(hub),true);
        need(!hub.enabled()&&SpaceService.starts==starts&&hub.peerNoteCopies().isEmpty(),"Resume restarted explicit OFF or restored a withdrawn cache");
        System.out.println("PASS ordinary Notes: consent-only service wake, legacy lock/OFF denied, authenticated reconnect and foreground refresh bypass stale periodic poll without duplicate or regrant");
    }
}
