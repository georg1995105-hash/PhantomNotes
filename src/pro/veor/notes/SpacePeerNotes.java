package pro.veor.notes;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.AtomicFile;
import java.io.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/** Separate local snapshots of explicitly offered copies. Never published as originals. */
final class SpacePeerNotes {
    static final int MAX_ROWS=256, MAX_BODY=128*1024, MAX_BYTES=2*1024*1024, MAX_PEERS=16;
    static final long REFRESH_SECONDS=45;
    private static final String DIRECTORY="space-peer-notes-v1-";
    private static final String BLOCKED="blocked-";
    private static final int MAGIC=0x53504e31;
    private static final int PHOTOS_MAGIC=0x53504e32, PDF_MAGIC=0x53504e33, WAV_MAGIC=0x53504e34, HTML_MAGIC=0x53504e35, EXTRA_MAGIC=0x53504e36, INERT_MAGIC=0x53504e37;
    private static final int PHOTO_BUDGET=2*1024*1024+64*1024, PDF_BUDGET=4*1024*1024+256;
    private static final int PDF_GROUP_BUDGET=3*PDF_BUDGET;
    private static final int WAV_BUDGET=SpaceNotePhoto.MAX_WAV+256,WAV_GROUP_BUDGET=3*WAV_BUDGET;
    private static final int HTML_BUDGET=2*SpaceNotePhoto.MAX_HTML+256,HTML_GROUP_BUDGET=3*HTML_BUDGET;
    private static final int EXTRA_BUDGET=SpaceNotePhoto.MAX_BYTES+SpaceNotePhoto.MAX_MP3+256,EXTRA_GROUP_BUDGET=3*EXTRA_BUDGET;
    private static final int INERT_BUDGET=PeerInertFile.LIMIT*(PeerInertFile.MAX_BYTES+512),INERT_GROUP_BUDGET=3*INERT_BUDGET;
    private static final int DISK_BUDGET=MAX_BYTES+PHOTO_BUDGET+PDF_BUDGET+WAV_BUDGET+HTML_BUDGET+EXTRA_BUDGET+INERT_BUDGET;
    static final class Note {
        final String peer,device,title,body;
        final long id,revision;
        final boolean persisted;
        final List<SpaceNotePhoto> photos;
        Note(String peer,String device,long id,long revision,String title,String body,boolean persisted){
            this(peer,device,id,revision,title,body,persisted,Collections.emptyList());
        }
        Note(String peer,String device,long id,long revision,String title,String body,boolean persisted,List<SpaceNotePhoto> photos){
            this.peer=peer;this.device=device;this.id=id;this.revision=revision;this.title=title;this.body=body;this.persisted=persisted;
            this.photos=Collections.unmodifiableList(new ArrayList<>(photos));
        }
        Note withPhotos(List<SpaceNotePhoto> pictures){
            return photos.equals(pictures)?this:new Note(peer,device,id,revision,title,body,persisted,pictures);
        }
        // The text card may survive a media-only refresh. Media operations
        // continue to require the complete snapshot or the individual watch.
        boolean sameTextSnapshot(Note other){
            return other!=null&&id==other.id&&revision==other.revision&&persisted==other.persisted
                &&peer.equals(other.peer)&&title.equals(other.title)&&body.equals(other.body);
        }
        @Override public boolean equals(Object other){
            if(!(other instanceof Note))return false;
            Note n=(Note)other;
            return id==n.id&&revision==n.revision&&persisted==n.persisted&&peer.equals(n.peer)&&device.equals(n.device)&&title.equals(n.title)&&body.equals(n.body)&&photos.equals(n.photos);
        }
        @Override public int hashCode(){return Objects.hash(peer,device,id,revision,title,body,persisted,photos);}
    }
    private static final class Group {
        final File dir;
        final SecretKeySpec key;
        final Map<String,List<Note>> copies=new HashMap<>(),live=new HashMap<>();
        final Set<String> denied=new HashSet<>(),blocked,limited=new HashSet<>(),photosAllowed=new HashSet<>(),photosDenied=new HashSet<>(),voiceAllowed=new HashSet<>(),voiceDenied=new HashSet<>(),pdfAllowed=new HashSet<>(),pdfDenied=new HashSet<>(),wavAllowed=new HashSet<>(),wavDenied=new HashSet<>(),htmlAllowed=new HashSet<>(),htmlDenied=new HashSet<>(),extrasAllowed=new HashSet<>(),extrasDenied=new HashSet<>(),inertAllowed=new HashSet<>(),inertDenied=new HashSet<>();
        final Set<MediaWatch> mediaWatches=ConcurrentHashMap.newKeySet();
        final SharedPreferences quarantine;
        final String generation;
        final Map<String,Long> epoch=new HashMap<>();
        boolean restored,peerCap;
        Group(File root,String code,String generation,SharedPreferences quarantine){
            this.quarantine=quarantine;this.generation=generation;
            blocked=new HashSet<>(quarantine.getStringSet(BLOCKED+generation,Collections.emptySet()));
            dir=new File(root,DIRECTORY+generation);
            key=new SecretKeySpec(SpaceCode.digest("notes-private-peer-note-copies-v1:"+code+":"+generation),"AES");
        }
    }
    /** A view can be revoked while the encrypted cache is being rewritten, without waiting for UI polling. */
    private static final class MediaWatch implements AutoCloseable {
        final Group group;
        final String peer;
        final long note, revision;
        final SpaceNotePhoto attachment;
        final Runnable withdrawn;
        final AtomicBoolean closed=new AtomicBoolean();
        MediaWatch(Group group,Note note,SpaceNotePhoto attachment,Runnable withdrawn){
            this.group=group;peer=note.peer;this.note=note.id;revision=note.revision;
            this.attachment=attachment;this.withdrawn=withdrawn;
        }
        boolean isCurrent(List<Note> rows){
            for(Note row:rows)if(row.id==note&&row.revision==revision)
                for(SpaceNotePhoto item:row.photos)if(item==attachment)return true;
            return false;
        }
        void revoke(){
            if(!closed.compareAndSet(false,true))return;
            group.mediaWatches.remove(this);
            try{withdrawn.run();}catch(RuntimeException invalidated){/* Snapshot revocation still applies. */}
        }
        @Override public void close(){closed.set(true);group.mediaWatches.remove(this);}
    }
    private static void revokeMedia(Group g,String peer,List<Note> allowed,int scope){
        if(g==null)return;
        for(MediaWatch watch:g.mediaWatches)
            if((scope==0||inFamily(watch.attachment,scope))&&(peer==null||watch.peer.equals(peer))&&!watch.isCurrent(allowed))
                watch.revoke();
    }
    AutoCloseable watchPdf(Note n,SpaceNotePhoto item,Runnable withdrawn){return watchMedia(n,item,withdrawn,SpaceNotePhoto.PDF);}
    AutoCloseable watchWav(Note n,SpaceNotePhoto item,Runnable withdrawn){return watchMedia(n,item,withdrawn,SpaceNotePhoto.WAV);}
    AutoCloseable watchHtml(Note n,SpaceNotePhoto item,Runnable withdrawn){return watchMedia(n,item,withdrawn,SpaceNotePhoto.HTML);}
    AutoCloseable watchExtra(Note n,SpaceNotePhoto item,Runnable withdrawn){return watchMedia(n,item,withdrawn,SpaceNotePhoto.COMMON_MEDIA);}
    AutoCloseable watchInert(Note n,SpaceNotePhoto item,Runnable withdrawn){return watchMedia(n,item,withdrawn,SpaceNotePhoto.INERT);}
    private static boolean inFamily(SpaceNotePhoto item,int family){
        return family==SpaceNotePhoto.HTML?item.html():family==SpaceNotePhoto.COMMON_MEDIA?item.extra():item.ref.type==family;
    }
    private synchronized AutoCloseable watchMedia(Note n,SpaceNotePhoto item,Runnable withdrawn,int family){
        Group g=group;
        if(g==null||!accessible()||n==null||!n.persisted||item==null||!inFamily(item,family)||withdrawn==null
                ||g.denied.contains(n.peer)||(family==SpaceNotePhoto.INERT?g.inertDenied:family==SpaceNotePhoto.COMMON_MEDIA?g.extrasDenied:family==SpaceNotePhoto.HTML?g.htmlDenied:family==SpaceNotePhoto.WAV?g.wavDenied:g.pdfDenied).contains(n.peer))
            return null;
        MediaWatch watch=new MediaWatch(g,n,item,withdrawn);
        if(!watch.isCurrent(g.copies.getOrDefault(n.peer,Collections.emptyList())))return null;
        for(MediaWatch old:g.mediaWatches)if(old.closed.get())g.mediaWatches.remove(old);
        if(g.mediaWatches.size()>=4)return null;
        g.mediaWatches.add(watch);return watch;
    }
    private static final class Row {
        final long id,revision;
        final String label;
        final List<SpaceNotePhoto.Ref> photos;
        Row(long id,long revision,String label,List<SpaceNotePhoto.Ref> photos){this.id=id;this.revision=revision;this.label=label;this.photos=photos;}
        @Override public boolean equals(Object other){
            if(!(other instanceof Row))return false;
            Row r=(Row)other;return id==r.id&&revision==r.revision&&label.equals(r.label)&&photos.equals(r.photos);
        }
        @Override public int hashCode(){return Objects.hash(id,revision,label,photos);}
    }
    private final SpaceHub hub;
    private final File root;
    private final SharedPreferences quarantine;
    private final ScheduledThreadPoolExecutor work=new ScheduledThreadPoolExecutor(1);
    private Group group;
    private ScheduledFuture<?> next;

    SpacePeerNotes(SpaceHub hub){
        this.hub=hub;root=hub.app.getNoBackupFilesDir();
        quarantine=hub.app.getSharedPreferences("space-peer-note-quarantine",Context.MODE_PRIVATE);
        work.setRemoveOnCancelPolicy(true);
        work.setKeepAliveTime(15,TimeUnit.SECONDS);
        work.allowCoreThreadTimeOut(true);
    }
    synchronized void changeGroup(String code,String generation){
        if(root==null)return; // Android storage can be unavailable; never fall back to a relative path.
        revokeMedia(group,null,Collections.emptyList(),0);
        group=code.isEmpty()||!validId(generation)?null:new Group(root,code,generation,quarantine);
        Group current=group;
        if(next!=null){next.cancel(false);next=null;}
        work.execute(()->{
            synchronized(this){
                if(group!=current)return;
                File[] dirs=root.listFiles((d,n)->n.startsWith(DIRECTORY));
                if(dirs!=null)for(File dir:dirs)if(current==null||!dir.equals(current.dir)){
                    File[] files=dir.listFiles();
                    if(files!=null)for(File file:files)file.delete();
                    dir.delete();
                }
                SharedPreferences.Editor cleanup=quarantine.edit();
                boolean any=false;
                for(String old:quarantine.getAll().keySet())if(old.startsWith(BLOCKED)&&validId(old.substring(BLOCKED.length()))
                    &&(current==null||!old.equals(BLOCKED+current.generation))){
                    cleanup.remove(old);any=true;
                }
                if(any)cleanup.apply();
            }
        });
        if(current!=null)kick();
    }
    synchronized void offered(String peer,boolean live,boolean offered){offered(peer,live,offered,false);}
    synchronized void offered(String peer,boolean live,boolean offered,boolean photos){offered(peer,live,offered,photos,false);}
    synchronized void offered(String peer,boolean live,boolean offered,boolean photos,boolean voice){offered(peer,live,offered,photos,voice,false);}
    synchronized void offered(String peer,boolean live,boolean offered,boolean photos,boolean voice,boolean pdf){
        offered(peer,live,offered,photos,voice,pdf,false);
    }
    synchronized void offered(String peer,boolean live,boolean offered,boolean photos,boolean voice,boolean pdf,boolean wav){
        offered(peer,live,offered,photos,voice,pdf,wav,false);
    }
    synchronized void offered(String peer,boolean live,boolean offered,boolean photos,boolean voice,boolean pdf,boolean wav,boolean html){
        offered(peer,live,offered,photos,voice,pdf,wav,html,false);
    }
    synchronized void offered(String peer,boolean live,boolean offered,boolean photos,boolean voice,boolean pdf,boolean wav,boolean html,boolean extras){
        offered(peer,live,offered,photos,voice,pdf,wav,html,extras,false);
    }
    synchronized void offered(String peer,boolean live,boolean offered,boolean photos,boolean voice,boolean pdf,boolean wav,boolean html,boolean extras,boolean inert){
        Group g=group;
        if(g==null||!validId(peer))return;
        boolean wasDenied=g.denied.contains(peer);
        if(!live||offered)g.live.remove(peer);
        boolean nowDenied=!offered;
        if(!live||wasDenied!=nowDenied)g.epoch.put(peer,g.epoch.getOrDefault(peer,0L)+1);
        if(offered)g.denied.remove(peer);
        else if(g.denied.add(peer)){
            withdraw(g,peer);
            g.limited.remove(peer);
            hub.signal();
        }
        boolean changedMedia=g.photosAllowed.contains(peer)!=photos||g.voiceAllowed.contains(peer)!=voice||g.pdfAllowed.contains(peer)!=pdf||g.wavAllowed.contains(peer)!=wav||g.htmlAllowed.contains(peer)!=html||g.extrasAllowed.contains(peer)!=extras||g.inertAllowed.contains(peer)!=inert;
        if(pdf)g.pdfAllowed.add(peer);else g.pdfAllowed.remove(peer);
        boolean pdfRevoked=false;
        if(pdf)g.pdfDenied.remove(peer);else if(offered){
            pdfRevoked=g.pdfDenied.add(peer);
            if(pdfRevoked)revokeMedia(g,peer,Collections.emptyList(),SpaceNotePhoto.PDF);
        }
        if(wav)g.wavAllowed.add(peer);else g.wavAllowed.remove(peer);
        boolean wavRevoked=false;
        if(wav)g.wavDenied.remove(peer);else if(offered){
            wavRevoked=g.wavDenied.add(peer);
            if(wavRevoked)revokeMedia(g,peer,Collections.emptyList(),SpaceNotePhoto.WAV);
        }
        if(html)g.htmlAllowed.add(peer);else g.htmlAllowed.remove(peer);
        boolean htmlRevoked=false;
        if(html)g.htmlDenied.remove(peer);else if(offered){
            htmlRevoked=g.htmlDenied.add(peer);
            if(htmlRevoked)revokeMedia(g,peer,Collections.emptyList(),SpaceNotePhoto.HTML);
        }
        if(extras)g.extrasAllowed.add(peer);else g.extrasAllowed.remove(peer);
        boolean extrasRevoked=false;
        if(extras)g.extrasDenied.remove(peer);else if(offered){
            extrasRevoked=g.extrasDenied.add(peer);
            if(extrasRevoked)revokeMedia(g,peer,Collections.emptyList(),SpaceNotePhoto.COMMON_MEDIA);
        }
        if(inert)g.inertAllowed.add(peer);else g.inertAllowed.remove(peer);
        boolean inertRevoked=false;
        if(inert)g.inertDenied.remove(peer);else if(offered){
            inertRevoked=g.inertDenied.add(peer);
            if(inertRevoked)revokeMedia(g,peer,Collections.emptyList(),SpaceNotePhoto.INERT);
        }
        if(photos)g.photosAllowed.add(peer);else g.photosAllowed.remove(peer);
        if(voice)g.voiceAllowed.add(peer);else g.voiceAllowed.remove(peer);
        if(changedMedia)g.epoch.put(peer,g.epoch.getOrDefault(peer,0L)+1);
        if(photos)g.photosDenied.remove(peer);else if(offered)g.photosDenied.add(peer);
        if(voice)g.voiceDenied.remove(peer);else if(offered)g.voiceDenied.add(peer);
        if(offered&&(!voice||pdfRevoked||wavRevoked||htmlRevoked||extrasRevoked||inertRevoked))stripMedia(g,peer,photos,voice,pdf,wav,html,extras,inert);
        if(live&&(changedMedia||next==null||!g.copies.containsKey(peer)&&!g.live.containsKey(peer)&&next.getDelay(TimeUnit.SECONDS)>8))
            kick();
    }
    synchronized void disconnected(String peer){
        Group g=group;
        if(g!=null&&validId(peer)){
            g.epoch.put(peer,g.epoch.getOrDefault(peer,0L)+1);
            g.live.remove(peer);
            g.limited.remove(peer);
        }
    }
    private boolean block(Group g,String peer){
        g.blocked.add(peer);
        return g.quarantine.edit().putStringSet(BLOCKED+g.generation,new HashSet<>(g.blocked)).commit();
    }
    private void withdraw(Group g,String peer){
        revokeMedia(g,peer,Collections.emptyList(),0);
        File base=file(g,peer).getBaseFile();
        boolean present=g.copies.remove(peer)!=null||base.exists()||new File(base.getPath()+".bak").exists();
        if(present)block(g,peer);
        file(g,peer).delete();
    }
    private static List<Note> stripMedia(List<Note> original,boolean photos,boolean voice,boolean pdf,boolean wav,boolean html,boolean extras,boolean inert){
        List<Note> safe=new ArrayList<>(original.size());
        for(Note n:original){
            List<SpaceNotePhoto> keep=new ArrayList<>();
            for(SpaceNotePhoto item:n.photos)if(item.pdf()?pdf:item.wav()?wav:item.html()?html:item.extra()?extras:item.inert()?inert:item.voice()?voice:photos)keep.add(item);
            if(!keep.isEmpty()||!n.title.trim().isEmpty()||!n.body.trim().isEmpty())safe.add(n.withPhotos(keep));
        }
        return safe;
    }
    private void stripMedia(Group g,String peer,boolean photos,boolean voice,boolean pdf,boolean wav,boolean html,boolean extras,boolean inert){
        List<Note> original=g.copies.get(peer);
        File base=file(g,peer).getBaseFile();
        if(original==null&&(base.exists()||new File(base.getPath()+".bak").exists())&&!g.blocked.contains(peer)){
            try{original=read(g,peer);}catch(IOException invalid){withdraw(g,peer);return;}
        }
        if(original==null)return;
        List<Note> safe=stripMedia(original,photos,voice,pdf,wav,html,extras,inert);
        if(original.equals(safe))return;
        // Quarantine before rewriting so a failed/delayed write cannot restore removed attachments.
        keepPrunedSnapshot(g,peer,safe);
        hub.signal();
    }
    private void keepPrunedSnapshot(Group g,String peer,List<Note> safe){
        revokeMedia(g,peer,safe,0);
        // The authoritative catalogue can remove an attachment even without changing the note revision.
        // Persist a block before rewriting a live file, otherwise death between the two may revive it.
        if(!block(g,peer)){withdraw(g,peer);return;}
        try{setSnapshot(g,peer,safe,true);}catch(IOException failure){withdraw(g,peer);}
    }
    private void unblock(Group g,String peer){
        if(g.blocked.remove(peer))g.quarantine.edit().putStringSet(BLOCKED+g.generation,new HashSet<>(g.blocked)).commit();
    }
    private static final class ManifestRows extends ArrayList<Row>{
        boolean limited;
    }
    synchronized void kick(){
        if(group==null)return;
        if(next!=null&&!next.isDone()&&next.getDelay(TimeUnit.MILLISECONDS)<=150)return;
        if(next!=null)next.cancel(false);
        Group g=group;
        next=work.schedule(()->refresh(g),120,TimeUnit.MILLISECONDS);
    }
    private void refresh(Group g){
        boolean wasLimited;
        synchronized(this){
            if(group!=g)return;
            next=null;wasLimited=g.peerCap;g.peerCap=false;
        }
        restore(g);
        Map<String,String> sources=liveSources();
        boolean staleLive;
        synchronized(this){
            if(group!=g)return;
            staleLive=g.live.keySet().retainAll(sources.keySet());
        }
        for(Map.Entry<String,String> source:sources.entrySet()){
            String peer=source.getKey(),device=source.getValue();
            String ticket=hub.exchangeTicket();
            boolean persist=hub.peerAllowsNoteCopies(peer),photos=persist&&hub.peerAllowsNotePhotos(peer);
            boolean voice=photos&&hub.peerAllowsNoteVoice(peer),pdf=voice&&hub.peerAllowsNotePdf(peer),wav=voice&&hub.peerAllowsNoteWav(peer),html=voice&&hub.peerAllowsNoteHtml(peer),extras=voice&&hub.peerAllowsNoteExtras(peer),inert=voice&&hub.peerAllowsNoteInert(peer);
            long epoch;List<Note> existing;
            synchronized(this){
                if(group!=g)return;
                if(persist&&g.denied.contains(peer))continue;
                if(!canStorePeer(g,peer)){g.peerCap=true;continue;}
                epoch=g.epoch.getOrDefault(peer,0L);
                existing=(persist?g.copies:g.live).getOrDefault(peer,Collections.emptyList());
            }
            if(!allowed(g,peer,ticket,epoch,persist))continue;
            try{
                ManifestRows rows=catalogue(g,peer,ticket,epoch,persist,photos,voice,pdf,wav,html,extras,inert);
                Map<Long,Row> current=new HashMap<>();
                for(Row r:rows)current.put(r.id,r);
                // Prune deleted/hidden rows and individual removed photos before any download.
                List<Note> safe=new ArrayList<>(existing.size());
                for(Note n:existing){
                    Row row=current.get(n.id);
                    if(row==null||n.revision!=row.revision)continue;
                    List<SpaceNotePhoto> available=new ArrayList<>();
                    for(SpaceNotePhoto photo:n.photos)if(row.photos.contains(photo.ref))available.add(photo);
                    if(!available.isEmpty()||!n.title.trim().isEmpty()||!n.body.trim().isEmpty())
                        safe.add(n.withPhotos(available));
                }
                if(!safe.equals(existing)){
                    synchronized(this){
                        if(!allowed(g,peer,ticket,epoch,persist))continue;
                        if(persist)keepPrunedSnapshot(g,peer,safe);
                        else setSnapshot(g,peer,safe,false);
                    }
                    synchronized(this){existing=(persist?g.copies:g.live).getOrDefault(peer,Collections.emptyList());}
                    hub.signal();
                }
                Map<Long,Note> old=new HashMap<>();
                for(Note note:existing)old.put(note.id,note);
                List<Note> updated=new ArrayList<>(rows.size());
                int bytes=8,photoBytes=0,pdfBytes=0,wavBytes=0,htmlBytes=0,extraBytes=0,inertBytes=0;
                int pdfRoom,wavRoom,htmlRoom,extraRoom,inertRoom;
                synchronized(this){
                    pdfRoom=room(g,peer,SpaceNotePhoto.PDF);wavRoom=room(g,peer,SpaceNotePhoto.WAV);htmlRoom=room(g,peer,SpaceNotePhoto.HTML);
                    extraRoom=room(g,peer,SpaceNotePhoto.COMMON_MEDIA);inertRoom=room(g,peer,SpaceNotePhoto.INERT);
                }
                boolean limited=rows.limited;
                for(Row row:rows){
                    Note n=old.get(row.id);
                    if(n!=null&&n.revision==row.revision)
                        n=n.device.equals(device)?n:new Note(peer,device,n.id,n.revision,n.title,n.body,persist,n.photos);
                    else n=note(g,peer,device,row,ticket,epoch,persist,photos,voice,pdf,wav,html,extras,inert);
                    if(n==null){limited=true;continue;} // never store a truncated copy
                    int rowBytes=n.body.getBytes(java.nio.charset.StandardCharsets.UTF_8).length+3*(n.title.length()+n.device.length())+64;
                    if(bytes+rowBytes>MAX_BYTES){limited=true;continue;}
                    List<SpaceNotePhoto> available=new ArrayList<>();
                    for(SpaceNotePhoto.Ref ref:row.photos){
                        int cost=cost(ref);
                        if(ref.pdf()?pdfBytes+cost>pdfRoom:ref.wav()?wavBytes+cost>wavRoom:ref.html()?htmlBytes+cost>htmlRoom:ref.extra()?extraBytes+cost>extraRoom:ref.inert()?inertBytes+cost>inertRoom:photoBytes+cost>PHOTO_BUDGET){limited=true;continue;}
                        SpaceNotePhoto photo=null;
                        for(SpaceNotePhoto item:n.photos)if(item.ref.equals(ref)){photo=item;break;}
                        if(photo==null){
                            try{photo=photo(g,peer,row,ref,ticket,epoch);}
                            catch(IOException refused){limited=true;continue;}
                        }
                        if(ref.pdf())pdfBytes+=cost;else if(ref.wav())wavBytes+=cost;else if(ref.html())htmlBytes+=cost;else if(ref.extra())extraBytes+=cost;else if(ref.inert())inertBytes+=cost;else photoBytes+=cost;
                        available.add(photo);
                    }
                    if(n.title.trim().isEmpty()&&n.body.trim().isEmpty()&&available.isEmpty())continue;
                    bytes+=rowBytes;updated.add(n.withPhotos(available));
                }
                boolean changed=!updated.equals(existing);
                if(changed){
                    ManifestRows latest=catalogue(g,peer,ticket,epoch,persist,photos,voice,pdf,wav,html,extras,inert);
                    if(!rows.equals(latest)||rows.limited!=latest.limited)continue;
                }
                synchronized(this){
                    if(!allowedMedia(g,peer,ticket,epoch,persist,photos,voice,pdf,wav,html,extras,inert)
                            ||pdfBytes>room(g,peer,SpaceNotePhoto.PDF)||wavBytes>room(g,peer,SpaceNotePhoto.WAV)
                            ||htmlBytes>room(g,peer,SpaceNotePhoto.HTML)||extraBytes>room(g,peer,SpaceNotePhoto.COMMON_MEDIA)||inertBytes>room(g,peer,SpaceNotePhoto.INERT))continue;
                    if(changed)setSnapshot(g,peer,updated,persist);
                    if(limited?g.limited.add(peer):g.limited.remove(peer))changed=true;
                }
                if(changed)hub.signal();
            }catch(IOException|RuntimeException retryLater){/* no partial publication; retry on the next fresh offer or interval */}
        }
        synchronized(this){
            if(group!=g)return;
            if(wasLimited!=g.peerCap||staleLive)hub.signal();
            if(next==null&&!liveSources().isEmpty())
                next=work.schedule(()->refresh(g),REFRESH_SECONDS,TimeUnit.SECONDS);
        }
    }
    private void setSnapshot(Group g,String peer,List<Note> rows,boolean persist)throws IOException{
        Map<String,List<Note>> target=persist?g.copies:g.live;
        if(!rows.isEmpty()&&!canStorePeer(g,peer))throw new IOException("Notes device limit");
        if(persist)revokeMedia(g,peer,rows,0);
        if(rows.isEmpty()){
            if(persist)withdraw(g,peer);
            target.remove(peer);
        }else{
            if(persist){write(g,peer,rows);unblock(g,peer);}
            target.put(peer,Collections.unmodifiableList(rows));
        }
    }
    private static int cost(SpaceNotePhoto.Ref ref){return ref.length+(ref.inert()?512:40);}
    private static int room(Group group,String peer,int family){
        int used=0;
        for(Map.Entry<String,List<Note>> batch:group.copies.entrySet())if(!peer.equals(batch.getKey()))
            for(Note note:batch.getValue())for(SpaceNotePhoto item:note.photos)
                if(inFamily(item,family))used+=cost(item.ref);
        int perPeer=family==SpaceNotePhoto.INERT?INERT_BUDGET:family==SpaceNotePhoto.COMMON_MEDIA?EXTRA_BUDGET:family==SpaceNotePhoto.HTML?HTML_BUDGET:family==SpaceNotePhoto.WAV?WAV_BUDGET:PDF_BUDGET;
        int total=family==SpaceNotePhoto.INERT?INERT_GROUP_BUDGET:family==SpaceNotePhoto.COMMON_MEDIA?EXTRA_GROUP_BUDGET:family==SpaceNotePhoto.HTML?HTML_GROUP_BUDGET:family==SpaceNotePhoto.WAV?WAV_GROUP_BUDGET:PDF_GROUP_BUDGET;
        return Math.max(0,Math.min(perPeer,total-used));
    }
    private static List<Note> trimMedia(List<Note> original,int pdfRoom,int wavRoom,int htmlRoom,int extraRoom,int inertRoom){
        List<Note> safe=new ArrayList<>(original.size());
        for(Note row:original){
            List<SpaceNotePhoto> keep=new ArrayList<>();
            for(SpaceNotePhoto item:row.photos){
                int cost=cost(item.ref);
                if(item.pdf()){if(cost>pdfRoom)continue;pdfRoom-=cost;}
                else if(item.wav()){if(cost>wavRoom)continue;wavRoom-=cost;}
                else if(item.html()){if(cost>htmlRoom)continue;htmlRoom-=cost;}
                else if(item.extra()){if(cost>extraRoom)continue;extraRoom-=cost;}
                else if(item.inert()){if(cost>inertRoom)continue;inertRoom-=cost;}
                keep.add(item);
            }
            if(!keep.isEmpty()||!row.title.trim().isEmpty()||!row.body.trim().isEmpty())safe.add(row.withPhotos(keep));
        }
        return safe;
    }
    private static boolean canStorePeer(Group group,String peer){
        if(group.copies.containsKey(peer)||group.live.containsKey(peer))return true;
        int count=group.copies.size();
        for(String online:group.live.keySet())if(!group.copies.containsKey(online))count++;
        return count<MAX_PEERS;
    }
    synchronized boolean limited(){return group!=null&&accessible()&&(group.peerCap||!group.limited.isEmpty());}
    private void restore(Group g){
        synchronized(this){
            if(group!=g||g.restored)return;
            g.restored=true;
        }
        Set<String> linked=hub.linkedDevices().keySet();
        File[] files=g.dir.listFiles((dir,n)->n.matches("[a-f0-9]{32}\\.notes(?:\\.bak)?"));
        if(files==null)return;
        Set<String> peers=new LinkedHashSet<>();
        for(File f:files)peers.add(f.getName().substring(0,32));
        boolean loaded=false;
        for(String peer:peers){
            long epoch;
            synchronized(this){
                if(group!=g)return;
                if(!canStorePeer(g,peer)){g.peerCap=true;continue;}
                if(g.denied.contains(peer)||g.blocked.contains(peer)||!linked.contains(peer)||hub.self().equals(peer))continue;
                epoch=g.epoch.getOrDefault(peer,0L);
            }
            List<Note> entries;
            try{entries=read(g,peer);}catch(IOException|RuntimeException invalid){continue;}
            synchronized(this){
                if(group!=g)return;
                if(!g.denied.contains(peer)&&!g.blocked.contains(peer)&&epoch==g.epoch.getOrDefault(peer,0L)&&!entries.isEmpty()){
                    if(g.photosDenied.contains(peer)||g.voiceDenied.contains(peer)||g.pdfDenied.contains(peer)
                            ||g.wavDenied.contains(peer)||g.htmlDenied.contains(peer)||g.extrasDenied.contains(peer)||g.inertDenied.contains(peer))
                        entries=stripMedia(entries,!g.photosDenied.contains(peer),!g.voiceDenied.contains(peer),
                                !g.pdfDenied.contains(peer),!g.wavDenied.contains(peer),!g.htmlDenied.contains(peer),!g.extrasDenied.contains(peer),!g.inertDenied.contains(peer));
                    List<Note> withinBudget=trimMedia(entries,room(g,peer,SpaceNotePhoto.PDF),room(g,peer,SpaceNotePhoto.WAV),room(g,peer,SpaceNotePhoto.HTML),room(g,peer,SpaceNotePhoto.COMMON_MEDIA),room(g,peer,SpaceNotePhoto.INERT));
                    if(!withinBudget.equals(entries))g.limited.add(peer);
                    entries=withinBudget;
                    if(!entries.isEmpty()){g.copies.put(peer,entries);loaded=true;}
                }
            }
        }
        if(loaded)hub.signal();
    }
    private Map<String,String> liveSources(){
        Map<String,String> peers=hub.linkedDevices();
        peers.keySet().removeIf(peer->!hub.peerNotes(peer));
        return peers;
    }
    private boolean accessible(){
        return hub.noteExchangeAllowed();
    }
    synchronized List<Note> list(){
        Group g=group;
        if(g==null||!accessible())return Collections.emptyList();
        List<Note> notes=new ArrayList<>();
        for(List<Note> batch:g.copies.values())notes.addAll(batch);
        for(Map.Entry<String,List<Note>> e:g.live.entrySet())
            if(!g.copies.containsKey(e.getKey())&&hub.peerNotes(e.getKey()))notes.addAll(e.getValue());
        notes.sort(Comparator.comparingLong((Note n)->n.revision).reversed().thenComparing(n->n.peer).thenComparingLong(n->n.id));
        return notes;
    }
    synchronized Note get(String peer,long id){
        Group g=group;
        if(g==null||!accessible())return null;
        for(Note n:g.copies.getOrDefault(peer,Collections.emptyList()))if(n.id==id)return n;
        if(hub.peerNotes(peer))for(Note n:g.live.getOrDefault(peer,Collections.emptyList()))if(n.id==id)return n;
        return null;
    }
    private synchronized boolean allowed(Group g,String peer,String ticket,long epoch,boolean persist){
        return group==g&&accessible()&&ticket.equals(hub.exchangeTicket())&&(persist?hub.peerAllowsNoteCopies(peer)&&!g.denied.contains(peer):hub.peerNotes(peer)&&!hub.peerAllowsNoteCopies(peer))&&epoch==g.epoch.getOrDefault(peer,0L);
    }
    private boolean allowedMedia(Group g,String peer,String ticket,long epoch,boolean persist,boolean photos,boolean voice,boolean pdf,boolean wav,boolean html,boolean extras,boolean inert){
        return allowed(g,peer,ticket,epoch,persist)&&(!photos||hub.peerAllowsNotePhotos(peer))
            &&(!voice||hub.peerAllowsNoteVoice(peer))&&(!pdf||hub.peerAllowsNotePdf(peer))&&(!wav||hub.peerAllowsNoteWav(peer))&&(!html||hub.peerAllowsNoteHtml(peer))&&(!extras||hub.peerAllowsNoteExtras(peer))&&(!inert||hub.peerAllowsNoteInert(peer));
    }
    private DataInputStream page(Group g,String peer,String ticket,long epoch,long id,long cursor,long revision,boolean persist,boolean photos,boolean voice,boolean pdf,boolean wav,boolean html,boolean extras,boolean inert)throws IOException{
        if(!allowedMedia(g,peer,ticket,epoch,persist,photos,voice,pdf,wav,html,extras,inert))throw new IOException();
        byte[] bytes=photos?hub.readPeerNotePhotos(peer,id,cursor,revision,"",voice,pdf,wav,html,extras,inert)
            :persist?hub.readPeerNoteCopies(peer,id,cursor,revision):hub.readPeerNotes(peer,id,cursor,revision);
        if(!allowedMedia(g,peer,ticket,epoch,persist,photos,voice,pdf,wav,html,extras,inert))throw new IOException();
        return new DataInputStream(new ByteArrayInputStream(bytes));
    }
    private SpaceNotePhoto photo(Group g,String peer,Row row,SpaceNotePhoto.Ref ref,String ticket,long epoch)throws IOException{
        byte[] bytes=new byte[ref.length];
        boolean filled=false,voice=ref.voice()||ref.pdf()||ref.wav()||ref.html()||ref.extra()||ref.inert(),sensitive=ref.pdf()||ref.wav()||ref.html()||ref.extra()||ref.inert();
        try{
            for(int start=0;start<ref.length;start+=SpaceNotePhoto.CHUNK){
                if(!allowedMedia(g,peer,ticket,epoch,true,true,voice,ref.pdf(),ref.wav(),ref.html(),ref.extra(),ref.inert()))throw new IOException();
                byte[] part=hub.readPeerNotePhotos(peer,row.id,start,row.revision,ref.id,voice,ref.pdf(),ref.wav(),ref.html(),ref.extra(),ref.inert());
                try{
                    if(part.length!=Math.min(SpaceNotePhoto.CHUNK,ref.length-start))throw new IOException();
                    System.arraycopy(part,0,bytes,start,part.length);
                }finally{if(sensitive)Arrays.fill(part,(byte)0);}
            }
            if(!allowedMedia(g,peer,ticket,epoch,true,true,voice,ref.pdf(),ref.wav(),ref.html(),ref.extra(),ref.inert()))throw new IOException();
            SpaceNotePhoto media=new SpaceNotePhoto(ref,bytes);
            filled=true;return media;
        }finally{if(sensitive&&!filled)Arrays.fill(bytes,(byte)0);}
    }
    private ManifestRows catalogue(Group g,String peer,String ticket,long epoch,boolean persist,boolean photos,boolean voice,boolean pdf,boolean wav,boolean html,boolean extras,boolean inert)throws IOException{
        ManifestRows rows=new ManifestRows();
        long cursor=0;
        while(rows.size()<MAX_ROWS){
            try(DataInputStream in=page(g,peer,ticket,epoch,0,cursor,0,persist,photos,voice,pdf,wav,html,extras,inert)){
                int count=in.readUnsignedByte();boolean more=in.readBoolean();
                if(count>SpaceNoteData.ROWS||more&&count==0)throw new IOException();
                for(int i=0;i<count;i++){
                    long id=in.readLong(),revision=in.readLong();String label=in.readUTF();
                    if(id<=0||revision<0||cursor>0&&id>=cursor||label.codePointCount(0,label.length())>128)throw new IOException();
                    List<SpaceNotePhoto.Ref> refs=photos?SpaceNotePhoto.readRefs(in,pdf,wav,html,extras,inert):Collections.emptyList();
                    if(!voice&&refs.stream().anyMatch(SpaceNotePhoto.Ref::voice)||!pdf&&refs.stream().anyMatch(SpaceNotePhoto.Ref::pdf))
                        throw new IOException("Unexpected media attachment");
                    if(rows.size()<MAX_ROWS)rows.add(new Row(id,revision,label,refs));else rows.limited=true;
                    cursor=id;
                }
                if(in.read()!=-1)throw new IOException();
                if(!more)break;
                if(rows.size()>=MAX_ROWS)rows.limited=true;
            }
        }
        return rows;
    }
    private Note note(Group g,String peer,String device,Row row,String ticket,long epoch,boolean persist,boolean photos,boolean voice,boolean pdf,boolean wav,boolean html,boolean extras,boolean inert)throws IOException{
        String title=null;StringBuilder body=new StringBuilder();
        for(long offset=0;offset<=MAX_BODY;offset+=SpaceNoteData.CHARS){
            try(DataInputStream in=page(g,peer,ticket,epoch,row.id,offset,row.revision,persist,photos,voice,pdf,wav,html,extras,inert)){
                boolean more=in.readBoolean();String heading=in.readUTF(),part=in.readUTF();
                int chars=part.codePointCount(0,part.length());
                if(heading.codePointCount(0,heading.length())>256||chars>SpaceNoteData.CHARS
                    ||more&&chars!=SpaceNoteData.CHARS||title!=null&&!title.equals(heading)||in.read()!=-1)throw new IOException();
                title=heading;
                if(body.length()+part.length()>MAX_BODY)return null;
                body.append(part);
                if(!more)return new Note(peer,device,row.id,row.revision,title,body.toString(),persist);
            }
        }
        return null;
    }
    private static boolean validId(String value){return value!=null&&value.matches("[a-f0-9]{32}");}
    private static AtomicFile file(Group g,String peer){return new AtomicFile(new File(g.dir,peer+".notes"));}
    private static Cipher cipher(Group g,String peer,int mode,byte[] nonce)throws Exception{
        Cipher cipher=Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(mode,g.key,new GCMParameterSpec(128,nonce));cipher.updateAAD(peer.getBytes(java.nio.charset.StandardCharsets.US_ASCII));
        return cipher;
    }
    private List<Note> read(Group g,String peer)throws IOException{
        AtomicFile file=file(g,peer);
        try(FileInputStream source=file.openRead()){
            long length=source.getChannel().size();
            if(length<28||length>DISK_BUDGET+28)throw new IOException();
            DataInputStream encrypted=new DataInputStream(source);
            byte[] nonce=new byte[12],data=new byte[(int)length-12];encrypted.readFully(nonce);encrypted.readFully(data);
            try(DataInputStream in=new DataInputStream(new ByteArrayInputStream(cipher(g,peer,Cipher.DECRYPT_MODE,nonce).doFinal(data)))){
                int format=in.readInt();if(format!=MAGIC&&format!=PHOTOS_MAGIC&&format!=PDF_MAGIC&&format!=WAV_MAGIC&&format!=HTML_MAGIC&&format!=EXTRA_MAGIC&&format!=INERT_MAGIC)throw new IOException();
                int count=in.readInt();if(count<0||count>MAX_ROWS)throw new IOException();
                List<Note> rows=new ArrayList<>(count);Set<Long> ids=new HashSet<>();
                int photoBytes=0,pdfBytes=0,wavBytes=0,htmlBytes=0,extraBytes=0,inertBytes=0;
                for(int i=0;i<count;i++){
                    String label=in.readUTF();long id=in.readLong(),rev=in.readLong();String title=in.readUTF();
                    int bytes=in.readInt();if(id<=0||rev<0||label.length()>128||!ids.add(id)||bytes<0||bytes>MAX_BODY*3)throw new IOException();
                    byte[] body=new byte[bytes];in.readFully(body);String text=new String(body,java.nio.charset.StandardCharsets.UTF_8);
                    if(text.length()>MAX_BODY)throw new IOException();
                    List<SpaceNotePhoto> photos=new ArrayList<>();
                    if(format!=MAGIC)for(SpaceNotePhoto.Ref ref:SpaceNotePhoto.readRefs(in,format>=PDF_MAGIC,format>=WAV_MAGIC,format>=HTML_MAGIC,format>=EXTRA_MAGIC,format==INERT_MAGIC)){
                        if(ref.pdf()){
                            pdfBytes+=ref.length+40;if(pdfBytes>PDF_BUDGET)throw new IOException();
                        }else if(ref.wav()){
                            wavBytes+=ref.length+40;if(wavBytes>WAV_BUDGET)throw new IOException();
                        }else if(ref.html()){
                            htmlBytes+=ref.length+40;if(htmlBytes>HTML_BUDGET)throw new IOException();
                        }else if(ref.extra()){
                            extraBytes+=ref.length+40;if(extraBytes>EXTRA_BUDGET)throw new IOException();
                        }else if(ref.inert()){
                            inertBytes+=cost(ref);if(inertBytes>INERT_BUDGET)throw new IOException();
                        }else{
                            photoBytes+=ref.length+40;if(photoBytes>PHOTO_BUDGET)throw new IOException();
                        }
                        photos.add(SpaceNotePhoto.read(in,ref));
                    }
                    rows.add(new Note(peer,label,id,rev,title,text,true,photos));
                }
                if(in.read()!=-1)throw new IOException();
                return Collections.unmodifiableList(rows);
            }
        }catch(Exception invalid){throw new IOException(invalid);}
    }
    private void write(Group g,String peer,List<Note> rows)throws IOException{
        ByteArrayOutputStream data=new ByteArrayOutputStream();DataOutputStream out=new DataOutputStream(data);
        boolean photos=rows.stream().anyMatch(n->!n.photos.isEmpty());
        boolean pdf=rows.stream().anyMatch(n->n.photos.stream().anyMatch(SpaceNotePhoto::pdf));
        boolean wav=rows.stream().anyMatch(n->n.photos.stream().anyMatch(SpaceNotePhoto::wav));
        boolean html=rows.stream().anyMatch(n->n.photos.stream().anyMatch(SpaceNotePhoto::html));
        boolean extras=rows.stream().anyMatch(n->n.photos.stream().anyMatch(SpaceNotePhoto::extra));
        boolean inert=rows.stream().anyMatch(n->n.photos.stream().anyMatch(SpaceNotePhoto::inert));
        out.writeInt(inert?INERT_MAGIC:extras?EXTRA_MAGIC:html?HTML_MAGIC:wav?WAV_MAGIC:pdf?PDF_MAGIC:photos?PHOTOS_MAGIC:MAGIC);out.writeInt(rows.size());
        int photoBytes=0,pdfBytes=0,wavBytes=0,htmlBytes=0,extraBytes=0,inertBytes=0;
        for(Note n:rows){
            out.writeUTF(n.device);out.writeLong(n.id);out.writeLong(n.revision);out.writeUTF(n.title);
            byte[] body=n.body.getBytes(java.nio.charset.StandardCharsets.UTF_8);out.writeInt(body.length);out.write(body);
            if(photos){
                out.writeByte(n.photos.size());
                for(SpaceNotePhoto photo:n.photos){
                    photo.ref.write(out);
                    if(photo.pdf())pdfBytes+=photo.ref.length+40;else if(photo.wav())wavBytes+=photo.ref.length+40;else if(photo.html())htmlBytes+=photo.ref.length+40;else if(photo.extra())extraBytes+=photo.ref.length+40;else if(photo.inert())inertBytes+=cost(photo.ref);else photoBytes+=photo.ref.length+40;
                }
                for(SpaceNotePhoto photo:n.photos)photo.write(out);
            }
        }
        out.flush();
        if(data.size()>DISK_BUDGET||photoBytes>PHOTO_BUDGET||pdfBytes>PDF_BUDGET||wavBytes>WAV_BUDGET||htmlBytes>HTML_BUDGET||extraBytes>EXTRA_BUDGET||inertBytes>INERT_BUDGET)throw new IOException();
        if(!g.dir.isDirectory()&&!g.dir.mkdirs())throw new IOException();
        byte[] nonce=new byte[12];new java.security.SecureRandom().nextBytes(nonce);
        AtomicFile file=file(g,peer);FileOutputStream stream=null;
        try{
            byte[] encrypted=cipher(g,peer,Cipher.ENCRYPT_MODE,nonce).doFinal(data.toByteArray());
            stream=file.startWrite();stream.write(nonce);stream.write(encrypted);stream.getFD().sync();file.finishWrite(stream);stream=null;
        }catch(Exception failed){if(stream!=null)file.failWrite(stream);throw new IOException(failed);}
        // Android AtomicFile logs rename failure without throwing. Do not mark the
        // new copy durable (or lift revocation quarantine) before it is readable.
        if(!read(g,peer).equals(rows))throw new IOException();
    }
}
