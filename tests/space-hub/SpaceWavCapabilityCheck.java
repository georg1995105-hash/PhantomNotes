package pro.veor.notes;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;
import java.io.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.BooleanSupplier;

/** Production v8 scope and wire gate exercised with a fake authenticated link, not a network or database. */
final class SpaceWavCapabilityCheck {
    private static final String PEER="bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb";
    private static final String ATTACHMENT="aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa";
    private static final class TestContext extends Context {
        final Map<String,SharedPreferences> namespaces=new HashMap<>();
        @Override public SharedPreferences getSharedPreferences(String name,int flags){
            return namespaces.computeIfAbsent(name,x->new SharedPreferences());
        }
    }
    private static void need(boolean yes,String cause){if(!yes)throw new AssertionError(cause);}
    private static void await(BooleanSupplier done,String cause)throws Exception{
        long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(5);
        while(!done.getAsBoolean()){need(System.nanoTime()<deadline,cause);Thread.sleep(5);}
    }
    private static DataInputStream take(SpaceWire.Link link,int type)throws Exception{
        await(()->{synchronized(link.sent){return link.sent.stream().anyMatch(x->x[0]==type);}},"Missing wire type "+type);
        synchronized(link.sent){
            Iterator<byte[]> i=link.sent.iterator();
            while(i.hasNext()){
                byte[] p=i.next();
                if(p[0]==type){i.remove();return new DataInputStream(new ByteArrayInputStream(p,1,p.length-1));}
            }
        }
        throw new AssertionError("Lost message");
    }
    private static void greet(SpaceHub hub,SpaceWire.Link link,int version,boolean pdf,boolean wav)throws IOException{
        greet(hub,link,version,pdf,wav,false);
    }
    private static void greet(SpaceHub hub,SpaceWire.Link link,int version,boolean pdf,boolean wav,boolean html)throws IOException{
        greet(hub,link,version,pdf,wav,html,false);
    }
    private static void greet(SpaceHub hub,SpaceWire.Link link,int version,boolean pdf,boolean wav,boolean html,boolean extras)throws IOException{
        greet(hub,link,version,pdf,wav,html,extras,false);
    }
    private static void greet(SpaceHub hub,SpaceWire.Link link,int version,boolean pdf,boolean wav,boolean html,boolean extras,boolean inert)throws IOException{
        ByteArrayOutputStream data=new ByteArrayOutputStream();DataOutputStream out=new DataOutputStream(data);
        out.writeByte(1);out.writeUTF(PEER);out.writeUTF("Synthetic audio peer");out.writeUTF(SpaceCode.id());out.writeByte(version);
        out.writeBoolean(true);out.writeBoolean(true);out.writeBoolean(true);out.writeBoolean(true);
        if(version>=7)out.writeBoolean(pdf);
        if(version>=8)out.writeBoolean(wav);
        if(version>=9)out.writeBoolean(html);
        if(version>=10)out.writeBoolean(extras);
        if(version>=11)out.writeBoolean(inert);
        hub.message(link,data.toByteArray());
    }
    private static void hello(SpaceHub hub,SpaceWire.Link link,boolean pdf,boolean wav,boolean html,boolean extras)throws Exception{
        synchronized(link.sent){link.sent.removeIf(p->p[0]==1);}
        hub.hello(link);DataInputStream in=take(link,1);
        in.readUTF();in.readUTF();in.readUTF();
        need(in.readUnsignedByte()==11,"This build must announce v11 even on Android 9");
        for(int i=0;i<4;i++)need(in.readBoolean(),"Existing media flags incorrectly revoked");
        need(in.readBoolean()==pdf&&in.readBoolean()==wav&&in.readBoolean()==html&&in.readBoolean()==extras&&in.readBoolean()==hub.notesInertShared()&&in.read()==-1,
                "PDF, WAV, HTML and common-media capabilities must be independently encoded");
    }
    private static void answer(SpaceHub hub,SpaceWire.Link link,long id)throws IOException{
        ByteArrayOutputStream bytes=new ByteArrayOutputStream();DataOutputStream out=new DataOutputStream(bytes);
        out.writeByte(5);out.writeLong(id);out.writeBoolean(true);out.writeByte(23);
        hub.message(link,bytes.toByteArray());
    }
    public static void main(String[] args)throws Exception{
        Build.VERSION.SDK_INT=28;
        SpaceHub hub=SpaceHub.get(new TestContext());
        hub.change(SpaceCode.fresh());
        need(hub.shareNotes(true,hub.session()),"Could not seed scoped online-only consent");
        String scope=hub.prefs.getString("shared-note-scope","");
        hub.prefs.edit().putString("copy-note-scope",scope).putString("copy-note-photo-scope",scope)
                .putString("copy-note-voice-scope",scope).putString("copy-note-pdf-scope",scope).commit();
        need(hub.notesVoiceShared()&&!hub.notesPdfShared()&&!hub.notesWavShared(),"Old scope incorrectly expanded on Android 9");
        SpaceWire.Link link=new SpaceWire.Link();
        greet(hub,link,7,true,false);
        need(hub.peerAllowsNoteVoice(PEER)&&!hub.peerAllowsNotePdf(PEER)&&!hub.peerAllowsNoteWav(PEER),"Old protocol or PDF leaked on SDK28");
        hello(hub,link,false,false,false,false);
        need(hub.shareNotesAndCopies(hub.session(),hub.exchangeTicket()),"Could not approve existing authenticated scope");
        need(hub.notesWavShared()&&!hub.notesPdfShared(),"WAV is not independent on Android 9");
        hello(hub,link,false,true,true,true);
        greet(hub,link,8,false,true);
        need(hub.peerAllowsNoteWav(PEER)&&!hub.peerAllowsNotePdf(PEER),"WAV grant not understood without PDF on SDK28");
        FutureTask<byte[]> request=new FutureTask<>(()->hub.readPeerNotePhotos(PEER,17,0,9,ATTACHMENT,true,false,true));
        new Thread(request).start();
        DataInputStream pack=take(link,15);
        long seq=pack.readLong();
        need(pack.readLong()==17&&pack.readLong()==0&&pack.readLong()==9&&ATTACHMENT.equals(pack.readUTF())
                &&!pack.readBoolean()&&pack.read()==-1,"Wrong WAV-only request layout");
        answer(hub,link,seq);
        need(Arrays.equals(new byte[]{23},request.get(5,TimeUnit.SECONDS)),"WAV answer from exact route rejected");
        try{hub.readPeerNotePhotos(PEER,17,0,9,ATTACHMENT,true,true,true);throw new AssertionError("WAV+PDF chunk should fail");}
        catch(IOException expected){}
        // Old v8 preferences deliberately omit HTML. The new device reads WAV but does not expand old consent.
        hub.prefs.edit().remove("copy-note-html-scope").remove("copy-note-common-media-scope").commit();
        need(hub.notesWavShared()&&!hub.notesHtmlShared(),"Stored v8 approval enabled static HTML");
        hello(hub,link,false,true,false,false);
        // Model a newer sender's advertised PDF/WAV/HTML at the receiving SDK28 entry.
        greet(hub,link,9,true,true,true);
        need(!hub.peerAllowsNotePdf(PEER)&&hub.peerAllowsNoteWav(PEER)&&hub.peerAllowsNoteHtml(PEER),
                "A newer sender must not re-enable PDF on SDK28 or suppress its other attachments");
        FutureTask<byte[]> catalog=new FutureTask<>(()->hub.readPeerNotePhotos(PEER,0,0,0,"",true,false,true,true));
        new Thread(catalog).start();
        DataInputStream metadata=take(link,16);
        long listSeq=metadata.readLong();
        need(metadata.readLong()==0&&metadata.readLong()==0&&metadata.readLong()==0&&metadata.readUTF().isEmpty()
            &&metadata.readUnsignedByte()==2&&metadata.read()==-1,"SDK28 v9 combined catalogue requested PDF");
        answer(hub,link,listSeq);
        need(Arrays.equals(new byte[]{23},catalog.get(5,TimeUnit.SECONDS)),"Combined v9 catalogue answer rejected");
        FutureTask<byte[]> html=new FutureTask<>(()->hub.readPeerNotePhotos(PEER,17,0,9,ATTACHMENT,true,false,false,true));
        new Thread(html).start();
        DataInputStream chunk=take(link,16);
        long htmlSeq=chunk.readLong();
        need(chunk.readLong()==17&&chunk.readLong()==0&&chunk.readLong()==9&&ATTACHMENT.equals(chunk.readUTF())
            &&chunk.readUnsignedByte()==0&&chunk.read()==-1,"HTML-only request mixes media scopes");
        answer(hub,link,htmlSeq);
        need(Arrays.equals(new byte[]{23},html.get(5,TimeUnit.SECONDS)),"HTML-only answer rejected");
        try{hub.readPeerNotePhotos(PEER,17,0,9,ATTACHMENT,true,false,true,true);throw new AssertionError("HTML+WAV chunk should fail");}
        catch(IOException expected){}
        // Old v9 scope did give HTML, but never includes the additional.
        hub.prefs.edit().putString("copy-note-html-scope",scope).commit();
        need(hub.notesHtmlShared()&&!hub.notesExtrasShared()&&!hub.peerAllowsNoteExtras(PEER),
            "Stored or advertised v9 consent exposed v10 common media");
        hello(hub,link,false,true,true,false);
        try{hub.readPeerNotePhotos(PEER,17,0,9,ATTACHMENT,true,false,false,false,true);
            throw new AssertionError("v9 peer enabled v10 common-media request");}catch(IOException expected){}
        greet(hub,link,10,true,true,true,true);
        need(!hub.peerAllowsNotePdf(PEER)&&hub.peerAllowsNoteExtras(PEER),
            "Authorized common media unavailable on SDK28 or enabled unsupported PDF");
        FutureTask<byte[]> combined=new FutureTask<>(()->hub.readPeerNotePhotos(PEER,0,0,0,"",true,false,true,true,true));
        new Thread(combined).start();
        DataInputStream v10List=take(link,17);long v10Seq=v10List.readLong();
        need(v10List.readLong()==0&&v10List.readLong()==0&&v10List.readLong()==0&&v10List.readUTF().isEmpty()
            &&v10List.readUnsignedByte()==6&&v10List.read()==-1,"Wrong exact v10 catalogue layout");
        answer(hub,link,v10Seq);
        need(Arrays.equals(new byte[]{23},combined.get(5,TimeUnit.SECONDS)),"v10 catalogue answer rejected");
        FutureTask<byte[]> additional=new FutureTask<>(()->hub.readPeerNotePhotos(PEER,17,0,9,ATTACHMENT,true,false,false,false,true));
        new Thread(additional).start();
        DataInputStream v10Chunk=take(link,17);long v10ChunkSeq=v10Chunk.readLong();
        need(v10Chunk.readLong()==17&&v10Chunk.readLong()==0&&v10Chunk.readLong()==9&&ATTACHMENT.equals(v10Chunk.readUTF())
            &&v10Chunk.readUnsignedByte()==0&&v10Chunk.read()==-1,"Common-media request mixes scopes");
        greet(hub,link,10,true,true,true,false);
        answer(hub,link,v10ChunkSeq);
        try{additional.get(5,TimeUnit.SECONDS);throw new AssertionError("In-flight answer accepted after common-media revoke");}
        catch(ExecutionException withdrawn){need(withdrawn.getCause() instanceof IOException,"Wrong denial");}
        need(hub.peerAllowsNoteHtml(PEER)&&hub.peerAllowsNoteWav(PEER)&&!hub.peerAllowsNoteExtras(PEER),"Common-media revoke changed legacy grants");
        need(hub.shareNotesAndCopies(hub.session(),hub.exchangeTicket())&&hub.notesHtmlShared()&&hub.notesExtrasShared(),
                "Existing explicit approval did not add common media");
        greet(hub,link,10,true,true,true,true);
        need(!hub.peerAllowsNoteInert(PEER),"v10 implicitly allowed a generic original");
        try{hub.readPeerNotePhotos(PEER,17,0,9,ATTACHMENT,true,false,false,false,false,true);
            throw new AssertionError("v10 enabled opcode 18");}catch(IOException denied){}
        greet(hub,link,11,true,true,true,true,true);
        need(hub.peerAllowsNoteInert(PEER)&&!hub.peerAllowsNotePdf(PEER),"v11 extras enabled unsupported PDF on API28");
        FutureTask<byte[]> manifest=new FutureTask<>(()->hub.readPeerNotePhotos(PEER,0,0,0,"",true,false,true,true,true,true));
        new Thread(manifest).start();
        DataInputStream v11List=take(link,18);long v11Seq=v11List.readLong();
        need(v11List.readLong()==0&&v11List.readLong()==0&&v11List.readLong()==0&&v11List.readUTF().isEmpty()
            &&v11List.readUnsignedByte()==14&&v11List.read()==-1,"Wrong exact v11 combined catalogue layout");
        answer(hub,link,v11Seq);
        need(Arrays.equals(new byte[]{23},manifest.get(5,TimeUnit.SECONDS)),"v11 catalogue answer rejected");
        try{hub.readPeerNotePhotos(PEER,17,0,9,ATTACHMENT,true,false,true,false,false,true);
            throw new AssertionError("Original chunk mixes permissions");}catch(IOException denied){}
        FutureTask<byte[]> raw=new FutureTask<>(()->hub.readPeerNotePhotos(PEER,17,0,9,ATTACHMENT,true,false,false,false,false,true));
        new Thread(raw).start();
        DataInputStream v11Chunk=take(link,18);long v11ChunkSeq=v11Chunk.readLong();
        need(v11Chunk.readLong()==17&&v11Chunk.readLong()==0&&v11Chunk.readLong()==9&&ATTACHMENT.equals(v11Chunk.readUTF())
            &&v11Chunk.readUnsignedByte()==0&&v11Chunk.read()==-1,"Wrong exact v11 original chunk layout");
        greet(hub,link,11,true,true,true,true,false);
        answer(hub,link,v11ChunkSeq);
        try{raw.get(5,TimeUnit.SECONDS);throw new AssertionError("In-flight answer accepted after original-only revoke");}
        catch(ExecutionException withdrawn){need(withdrawn.getCause() instanceof IOException,"Wrong original denial");}
        need(hub.peerAllowsNoteWav(PEER)&&hub.peerAllowsNoteHtml(PEER)&&hub.peerAllowsNoteExtras(PEER)&&!hub.peerAllowsNoteInert(PEER),
            "Original-only withdrawal changed other media grants");
        need(hub.shareNotes(false,hub.session())&&!hub.notesWavShared()&&!hub.notesPdfShared()&&!hub.notesHtmlShared()
            &&!hub.notesExtrasShared()&&!hub.notesInertShared()&&!hub.notesCopiesShared(),"Stopping sharing failed to revoke all copy capabilities");
        System.out.println("PASS SDK28 mixed v7/v8/v9/v10/v11: copied HTML, WAV and common media independently, no PDF, exact scope and in-flight revoke");
        System.exit(0);
    }
}
