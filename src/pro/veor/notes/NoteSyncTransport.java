package pro.veor.notes;

import java.io.*;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import okhttp3.*;
import okio.ByteString;

/** A bounded synchronous client, owned exclusively by the background sync worker. */
final class NoteSyncTransport implements Closeable {
    static final int CHUNK=262144;
    static final byte[] ZERO=new byte[16];
    private static final byte[] DISCONNECTED=new byte[0];
    private static final OkHttpClient HTTP=new OkHttpClient.Builder()
        .connectTimeout(10,TimeUnit.SECONDS).pingInterval(20,TimeUnit.SECONDS)
        .followRedirects(false).followSslRedirects(false).build();
    private final SpaceCode code;
    private final BooleanSupplier active;
    @FunctionalInterface interface LocalExchange {byte[] request(byte[] body)throws IOException;}
 private final LocalExchange local;
 private final WebSocket socket;
    private final LinkedBlockingQueue<byte[]> replies=new LinkedBlockingQueue<>(1);
    private final java.util.concurrent.CountDownLatch opened=new java.util.concurrent.CountDownLatch(1);
    private volatile boolean connected;
    private volatile String issue="Нет связи с ретранслятором";
    static final class LinkFailure extends IOException {
        LinkFailure(String reason){super(reason);}
    }
    static final class Quota extends IOException {
        Quota(){super("Хранилище синхронизации заполнено");}
    }

    NoteSyncTransport(SpaceCode code,BooleanSupplier active){
        this.code=code;this.active=active;this.local=null;
        Request req=new Request.Builder().url("wss://"+code.host+"/notes-space/v1")
            .header("Authorization","Bearer "+code.room).header("X-Device",SpaceCode.id())
            .header("X-Notes-Sync","1").build();
        socket=HTTP.newWebSocket(req,new WebSocketListener(){
            public void onOpen(WebSocket s,Response res){connected=true;opened.countDown();}
            public void onMessage(WebSocket s,ByteString msg){
                if(msg.size()==0||msg.size()>CHUNK+64||!replies.offer(msg.toByteArray()))s.cancel();
            }
            public void onFailure(WebSocket s,Throwable e,Response r){
                if(r!=null){
                    if(r.code()==403)issue="Ретранслятор отклонил ключ группы";
                    if(r.code()==404)issue="Ретранслятор не поддерживает синхронизацию";
                }
                lost();
            }
            public void onClosed(WebSocket s,int n,String msg){lost();}
            public void onClosing(WebSocket s,int n,String msg){s.close(n,null);lost();}
        });
    }
    private void lost(){connected=false;opened.countDown();replies.offer(DISCONNECTED);}
    NoteSyncTransport(SpaceCode code,BooleanSupplier active,LocalExchange local){
  this.code=code;this.active=active;this.local=local;this.socket=null;
 }
 public void close(){if(socket!=null)socket.cancel();}
    void checkActive()throws InterruptedIOException{
        if(Thread.currentThread().isInterrupted()||!active.getAsBoolean())
            throw new InterruptedIOException("Синхронизация остановлена");
    }
 byte[] request(byte[] data)throws IOException{
  checkActive();
  if(local!=null){
   byte[] reply=local.request(data);
   checkActive();
   if(reply==null||reply.length==0||reply.length>CHUNK+64)throw new LinkFailure("Недопустимый ответ первого устройства");
   if(reply[0]=='Q')throw new Quota();
   return reply;
  }
        try{
            if(!opened.await(15,TimeUnit.SECONDS)||!connected)throw new LinkFailure(issue);
            checkActive();
            if(!socket.send(ByteString.of(data)))throw new LinkFailure(issue);
            byte[] reply=replies.poll(25,TimeUnit.SECONDS);
            if(reply==null||reply.length==0)throw new LinkFailure(issue);
            if(reply[0]=='Q')throw new Quota();
            return reply;
        }catch(InterruptedException e){Thread.currentThread().interrupt();throw new InterruptedIOException("Синхронизация прервана");}
    }
    byte[] seal(boolean writing,String domain,byte[] id,byte[] payload)throws IOException{
        try{return code.crypt(writing,domain,SpaceCode.hex(id),0,payload);}
        catch(GeneralSecurityException|IllegalArgumentException ex){throw new IOException("Повреждены данные синхронизации",ex);}
    }
    private byte[] address(byte[] body)throws IOException{
        try{return binary(code.proof("notes-sync-chunk-v1:"+SpaceCode.hex(MessageDigest.getInstance("SHA-256").digest(body))));}
        catch(GeneralSecurityException e){throw new IOException(e);}
    }
    private byte[] uploadChunk(byte[] clear)throws IOException{
        byte[] key=address(clear);
        byte[] check=request(message('H',key));
        if(check.length!=1)throw new IOException();
        if(check[0]=='N'){
            byte[] reply=request(message('B',key,seal(true,"notes-sync-chunk-v1",key,clear)));
            if(reply.length!=1||reply[0]!='Y')throw new IOException();
        }else if(check[0]!='Y')throw new IOException();
        return key;
    }
    private byte[] readChunk(byte[] key)throws IOException{
        byte[] reply=request(message('G',key));
        if(reply.length==1&&reply[0]=='N')return null;
        if(reply.length<29||reply[0]!='Y')throw new IOException("Не найден блок заметки");
        byte[] clear=seal(false,"notes-sync-chunk-v1",key,Arrays.copyOfRange(reply,1,reply.length));
        if(!MessageDigest.isEqual(key,address(clear)))throw new IOException("Повреждён блок заметки");
        return clear;
    }
    private byte[] downloadChunk(byte[] key)throws IOException{
        byte[] chunk=readChunk(key);
        if(chunk==null)throw new IOException("Не найден блок заметки");
        return chunk;
    }
    boolean available(byte[] key)throws IOException{
        byte[] manifest=readChunk(key);
        if(manifest==null)return false;
        validateManifest(manifest);
        if(manifest.length==0)return true;
        byte[] reply=request(message('H',manifest));
        if(reply.length!=1||reply[0]!='Y'&&reply[0]!='N')throw new IOException("Нельзя проверить вложение");
        return reply[0]=='Y';
    }
    private static void validateManifest(byte[] manifest)throws IOException{
        if(manifest.length%32!=0||manifest.length>CHUNK)throw new IOException("Повреждён список блоков");
    }
    byte[] upload(InputStream in)throws IOException{
        ByteArrayOutputStream manifest=new ByteArrayOutputStream();
        byte[] chunk=new byte[CHUNK];
        int n;
        while((n=readBlock(in,chunk))>0){
            if(manifest.size()+32>CHUNK)throw new IOException("Вложение превышает 2 ГиБ");
            manifest.write(uploadChunk(n==CHUNK?chunk:Arrays.copyOf(chunk,n)));
        }
        return uploadChunk(manifest.toByteArray());
    }
    void download(byte[] key,OutputStream out,long maximum)throws IOException{
        byte[] manifest=downloadChunk(key);
        validateManifest(manifest);
        long length=0;
        for(int i=0;i<manifest.length;i+=32){
            byte[] block=downloadChunk(Arrays.copyOfRange(manifest,i,i+32));
            length+=block.length;
            if(length>maximum||i+32<manifest.length&&block.length!=CHUNK)
                throw new IOException("Повреждён размер вложения");
            out.write(block);
        }
    }
    private static int readBlock(InputStream in,byte[] bytes)throws IOException{
        int pos=0,n;
        while(pos<bytes.length&&(n=in.read(bytes,pos,bytes.length-pos))!=-1)pos+=n;
        return pos;
    }
    static byte[] binary(String text){
        if(!text.matches("[a-f0-9]+")||text.length()%2!=0)throw new IllegalArgumentException();
        byte[] result=new byte[text.length()/2];
        for(int i=0;i<result.length;i++)result[i]=(byte)Integer.parseInt(text.substring(i*2,i*2+2),16);
        return result;
    }
    static byte[] message(int opcode,byte[]... pieces)throws IOException{
        ByteArrayOutputStream out=new ByteArrayOutputStream();
        out.write(opcode);
        for(byte[] piece:pieces)out.write(piece);
        return out.toByteArray();
    }
}
