package pro.veor.notes;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.AtomicFile;
import java.io.*;
import java.util.*;
import java.util.concurrent.*;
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
    private static final int PHOTOS_MAGIC=0x53504e32, PHOTO_BUDGET=2*1024*1024+64*1024;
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
        final Set<String> denied=new HashSet<>(),blocked,limited=new HashSet<>(),photosAllowed=new HashSet<>(),photosDenied=new HashSet<>(),voiceAllowed=new HashSet<>(),voiceDenied=new HashSet<>();
        final SharedPreferences quarantine;
        final String generation;
        final Map<String,Long> epoch=new HashMap<>();
        boolean restored;
        Group(File root,String code,String generation,SharedPreferences quarantine){
            this.quarantine=quarantine;this.generation=generation;
            blocked=new HashSet<>(quarantine.getStringSet(BLOCKED+generation,Collections.emptySet()));
            dir=new File(root,DIRECTORY+generation);
            key=new SecretKeySpec(SpaceCode.digest("notes-private-peer-note-copies-v1:"+code+":"+generation),"AES");
        }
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
    synchronized void offered(String peer,boolean live,boolean offered,boolean photos,boolean voice){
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
        boolean changedMedia=g.photosAllowed.contains(peer)!=photos||g.voiceAllowed.contains(peer)!=voice;
        if(photos)g.photosAllowed.add(peer);else g.photosAllowed.remove(peer);
        if(voice)g.voiceAllowed.add(peer);else g.voiceAllowed.remove(peer);
        if(changedMedia)g.epoch.put(peer,g.epoch.getOrDefault(peer,0L)+1);
        if(photos)g.photosDenied.remove(peer);else if(offered)g.photosDenied.add(peer);
        if(voice)g.voiceDenied.remove(peer);else if(offered)g.voiceDenied.add(peer);
        if(offered&&!voice)stripMedia(g,peer,photos,false);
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
    private void block(Group g,String peer){
        if(g.blocked.add(peer))g.quarantine.edit().putStringSet(BLOCKED+g.generation,new HashSet<>(g.blocked)).commit();
    }
    private void withdraw(Group g,String peer){
        File base=file(g,peer).getBaseFile();
        boolean present=g.copies.remove(peer)!=null||base.exists()||new File(base.getPath()+".bak").exists();
        if(present)block(g,peer);
        file(g,peer).delete();
    }
    private static List<Note> stripMedia(List<Note> original,boolean photos,boolean voice){
        List<Note> safe=new ArrayList<>(original.size());
        for(Note n:original){
            List<SpaceNotePhoto> keep=new ArrayList<>();
            for(SpaceNotePhoto item:n.photos)if(item.voice()?voice:photos)keep.add(item);
            if(!keep.isEmpty()||!n.title.trim().isEmpty()||!n.body.trim().isEmpty())safe.add(n.withPhotos(keep));
        }
        return safe;
    }
    private void stripMedia(Group g,String peer,boolean photos,boolean voice){
        List<Note> original=g.copies.get(peer);
        File base=file(g,peer).getBaseFile();
        if(original==null&&(base.exists()||new File(base.getPath()+".bak").exists())&&!g.blocked.contains(peer)){
            try{original=read(g,peer);}catch(IOException invalid){withdraw(g,peer);return;}
        }
        if(original==null)return;
        List<Note> safe=stripMedia(original,photos,voice);
        if(original.equals(safe))return;
        // Quarantine before rewriting so a failed/delayed write cannot restore removed attachments.
        block(g,peer);
        try{setSnapshot(g,peer,safe,true);}catch(IOException failure){withdraw(g,peer);}
        hub.signal();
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
        synchronized(this){if(group!=g)return;next=null;}
        restore(g);
        Map<String,String> sources=liveSources();
        for(Map.Entry<String,String> source:sources.entrySet()){
            String peer=source.getKey(),device=source.getValue();
            String ticket=hub.exchangeTicket();
            boolean persist=hub.peerAllowsNoteCopies(peer),photos=persist&&hub.peerAllowsNotePhotos(peer);
            boolean voice=photos&&hub.peerAllowsNoteVoice(peer);
            long epoch;List<Note> existing;
            synchronized(this){
                if(group!=g)return;
                if(persist&&g.denied.contains(peer))continue;
                epoch=g.epoch.getOrDefault(peer,0L);
                existing=(persist?g.copies:g.live).getOrDefault(peer,Collections.emptyList());
            }
            if(!allowed(g,peer,ticket,epoch,persist))continue;
            try{
                ManifestRows rows=catalogue(g,peer,ticket,epoch,persist,photos,voice);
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
                        try{setSnapshot(g,peer,safe,persist);}
                        catch(IOException saveFailure){
                            if(persist)withdraw(g,peer);
                        }
                    }
                    synchronized(this){existing=(persist?g.copies:g.live).getOrDefault(peer,Collections.emptyList());}
                    hub.signal();
                }
                Map<Long,Note> old=new HashMap<>();
                for(Note note:existing)old.put(note.id,note);
                List<Note> updated=new ArrayList<>(rows.size());
                int bytes=8,photoBytes=0;
                boolean limited=rows.limited;
                for(Row row:rows){
                    Note n=old.get(row.id);
                    if(n!=null&&n.revision==row.revision)
                        n=n.device.equals(device)?n:new Note(peer,device,n.id,n.revision,n.title,n.body,persist,n.photos);
                    else n=note(g,peer,device,row,ticket,epoch,persist,photos,voice);
                    if(n==null){limited=true;continue;} // never store a truncated copy
                    int rowBytes=n.body.getBytes(java.nio.charset.StandardCharsets.UTF_8).length+3*(n.title.length()+n.device.length())+64;
                    if(bytes+rowBytes>MAX_BYTES){limited=true;continue;}
                    List<SpaceNotePhoto> available=new ArrayList<>();
                    for(SpaceNotePhoto.Ref ref:row.photos){
                        if(photoBytes+ref.length+40>PHOTO_BUDGET){limited=true;continue;}
                        SpaceNotePhoto photo=null;
                        for(SpaceNotePhoto item:n.photos)if(item.ref.equals(ref)){photo=item;break;}
                        if(photo==null){
                            try{photo=photo(g,peer,row,ref,ticket,epoch);}
                            catch(IOException refused){limited=true;continue;}
                        }
                        photoBytes+=ref.length+40;available.add(photo);
                    }
                    if(n.title.trim().isEmpty()&&n.body.trim().isEmpty()&&available.isEmpty())continue;
                    bytes+=rowBytes;updated.add(n.withPhotos(available));
                }
                boolean changed=!updated.equals(existing);
                if(changed){
                    ManifestRows latest=catalogue(g,peer,ticket,epoch,persist,photos,voice);
                    if(!rows.equals(latest)||rows.limited!=latest.limited)continue;
                }
                synchronized(this){
                    if(!allowed(g,peer,ticket,epoch,persist)||photos&&!hub.peerAllowsNotePhotos(peer)||voice&&!hub.peerAllowsNoteVoice(peer))continue;
                    if(changed)setSnapshot(g,peer,updated,persist);
                    if(limited?g.limited.add(peer):g.limited.remove(peer))changed=true;
                }
                if(changed)hub.signal();
            }catch(IOException|RuntimeException retryLater){/* no partial publication; retry on the next fresh offer or interval */}
        }
        synchronized(this){
            if(group==g&&next==null&&!liveSources().isEmpty())
                next=work.schedule(()->refresh(g),REFRESH_SECONDS,TimeUnit.SECONDS);
        }
    }
    private void setSnapshot(Group g,String peer,List<Note> rows,boolean persist)throws IOException{
        Map<String,List<Note>> target=persist?g.copies:g.live;
        if(rows.isEmpty()){
            if(persist)withdraw(g,peer);
            target.remove(peer);
        }else{
            if(persist){write(g,peer,rows);unblock(g,peer);}
            target.put(peer,Collections.unmodifiableList(rows));
        }
    }
    synchronized boolean limited(){return group!=null&&accessible()&&!group.limited.isEmpty();}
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
                if(group!=g||g.copies.size()>=MAX_PEERS)return;
                if(g.denied.contains(peer)||g.blocked.contains(peer)||!linked.contains(peer)||hub.self().equals(peer))continue;
                epoch=g.epoch.getOrDefault(peer,0L);
            }
            List<Note> entries;
            try{entries=read(g,peer);}catch(IOException|RuntimeException invalid){continue;}
            synchronized(this){
                if(group!=g)return;
                if(!g.denied.contains(peer)&&!g.blocked.contains(peer)&&epoch==g.epoch.getOrDefault(peer,0L)&&!entries.isEmpty()){
                    if(g.photosDenied.contains(peer)||g.voiceDenied.contains(peer))
                        entries=stripMedia(entries,!g.photosDenied.contains(peer),!g.voiceDenied.contains(peer));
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
    private DataInputStream page(Group g,String peer,String ticket,long epoch,long id,long cursor,long revision,boolean persist,boolean photos,boolean voice)throws IOException{
        if(!allowed(g,peer,ticket,epoch,persist)||photos&&!hub.peerAllowsNotePhotos(peer)||voice&&!hub.peerAllowsNoteVoice(peer))throw new IOException();
        byte[] bytes=photos?hub.readPeerNotePhotos(peer,id,cursor,revision,"",voice)
            :persist?hub.readPeerNoteCopies(peer,id,cursor,revision):hub.readPeerNotes(peer,id,cursor,revision);
        if(!allowed(g,peer,ticket,epoch,persist)||photos&&!hub.peerAllowsNotePhotos(peer)||voice&&!hub.peerAllowsNoteVoice(peer))throw new IOException();
        return new DataInputStream(new ByteArrayInputStream(bytes));
    }
    private SpaceNotePhoto photo(Group g,String peer,Row row,SpaceNotePhoto.Ref ref,String ticket,long epoch)throws IOException{
        byte[] bytes=new byte[ref.length];
        for(int start=0;start<ref.length;start+=SpaceNotePhoto.CHUNK){
            if(!allowed(g,peer,ticket,epoch,true)||!hub.peerAllowsNotePhotos(peer)||ref.voice()&&!hub.peerAllowsNoteVoice(peer))throw new IOException();
            byte[] part=hub.readPeerNotePhotos(peer,row.id,start,row.revision,ref.id,ref.voice());
            if(part.length!=Math.min(SpaceNotePhoto.CHUNK,ref.length-start))throw new IOException();
            System.arraycopy(part,0,bytes,start,part.length);
        }
        if(!allowed(g,peer,ticket,epoch,true)||!hub.peerAllowsNotePhotos(peer)||ref.voice()&&!hub.peerAllowsNoteVoice(peer))throw new IOException();
        return new SpaceNotePhoto(ref,bytes);
    }
    private ManifestRows catalogue(Group g,String peer,String ticket,long epoch,boolean persist,boolean photos,boolean voice)throws IOException{
        ManifestRows rows=new ManifestRows();
        long cursor=0;
        while(rows.size()<MAX_ROWS){
            try(DataInputStream in=page(g,peer,ticket,epoch,0,cursor,0,persist,photos,voice)){
                int count=in.readUnsignedByte();boolean more=in.readBoolean();
                if(count>SpaceNoteData.ROWS||more&&count==0)throw new IOException();
                for(int i=0;i<count;i++){
                    long id=in.readLong(),revision=in.readLong();String label=in.readUTF();
                    if(id<=0||revision<0||cursor>0&&id>=cursor||label.codePointCount(0,label.length())>128)throw new IOException();
                    List<SpaceNotePhoto.Ref> refs=photos?SpaceNotePhoto.readRefs(in):Collections.emptyList();
                    if(!voice&&refs.stream().anyMatch(SpaceNotePhoto.Ref::voice))throw new IOException("Unexpected voice attachment");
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
    private Note note(Group g,String peer,String device,Row row,String ticket,long epoch,boolean persist,boolean photos,boolean voice)throws IOException{
        String title=null;StringBuilder body=new StringBuilder();
        for(long offset=0;offset<=MAX_BODY;offset+=SpaceNoteData.CHARS){
            try(DataInputStream in=page(g,peer,ticket,epoch,row.id,offset,row.revision,persist,photos,voice)){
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
            if(length<28||length>MAX_BYTES+PHOTO_BUDGET+28)throw new IOException();
            DataInputStream encrypted=new DataInputStream(source);
            byte[] nonce=new byte[12],data=new byte[(int)length-12];encrypted.readFully(nonce);encrypted.readFully(data);
            try(DataInputStream in=new DataInputStream(new ByteArrayInputStream(cipher(g,peer,Cipher.DECRYPT_MODE,nonce).doFinal(data)))){
                int format=in.readInt();if(format!=MAGIC&&format!=PHOTOS_MAGIC)throw new IOException();
                int count=in.readInt();if(count<0||count>MAX_ROWS)throw new IOException();
                List<Note> rows=new ArrayList<>(count);Set<Long> ids=new HashSet<>();
                int photoBytes=0;
                for(int i=0;i<count;i++){
                    String label=in.readUTF();long id=in.readLong(),rev=in.readLong();String title=in.readUTF();
                    int bytes=in.readInt();if(id<=0||rev<0||label.length()>128||!ids.add(id)||bytes<0||bytes>MAX_BODY*3)throw new IOException();
                    byte[] body=new byte[bytes];in.readFully(body);String text=new String(body,java.nio.charset.StandardCharsets.UTF_8);
                    if(text.length()>MAX_BODY)throw new IOException();
                    List<SpaceNotePhoto> photos=new ArrayList<>();
                    if(format==PHOTOS_MAGIC)for(SpaceNotePhoto.Ref ref:SpaceNotePhoto.readRefs(in)){
                        photoBytes+=ref.length+40;if(photoBytes>PHOTO_BUDGET)throw new IOException();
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
        out.writeInt(photos?PHOTOS_MAGIC:MAGIC);out.writeInt(rows.size());
        int photoBytes=0;
        for(Note n:rows){
            out.writeUTF(n.device);out.writeLong(n.id);out.writeLong(n.revision);out.writeUTF(n.title);
            byte[] body=n.body.getBytes(java.nio.charset.StandardCharsets.UTF_8);out.writeInt(body.length);out.write(body);
            if(photos){
                out.writeByte(n.photos.size());
                for(SpaceNotePhoto photo:n.photos){photo.ref.write(out);photoBytes+=photo.ref.length+40;}
                for(SpaceNotePhoto photo:n.photos)photo.write(out);
            }
        }
        out.flush();
        if(data.size()>MAX_BYTES+PHOTO_BUDGET||photoBytes>PHOTO_BUDGET)throw new IOException();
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
