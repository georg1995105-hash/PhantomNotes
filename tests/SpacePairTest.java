package pro.veor.notes;

import java.io.*;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.*;

/** Java 8. The only test connections are to a loopback socket. */
public final class SpacePairTest {
    private static final String BASE="NOTESPAIR1:192.168.10.3:43210:";
    private static final String KEY=SpaceCode.hex(SpaceCode.random(32));
    private static final String QR=BASE+KEY;
    private static void check(boolean value){
        if(!value)throw new AssertionError();
    }

    // Keep production LAN validation intact. Stand in only for listen() so a test
    // never publishes a TCP listener on the build machine's physical interfaces.
    private static void set(SpacePairChannel channel,String name,Object value) throws Exception {
        Field field=SpacePairChannel.class.getDeclaredField(name);
        field.setAccessible(true);
        field.set(channel,value);
    }
    private static void shutdown(boolean expire) throws Exception {
        CountDownLatch waiting=new CountDownLatch(1);
        try(ServerSocket server=new ServerSocket(0,1,InetAddress.getLoopbackAddress()){
                public Socket accept() throws IOException {
                    waiting.countDown();
                    return super.accept();
                }
            }; SpacePairChannel channel=new SpacePairChannel()){
            set(channel,"listener",server);
            set(channel,"ticket",new SpacePairChannel.Ticket(QR));
            Method start=SpacePairChannel.class.getDeclaredMethod("start",int.class);
            start.setAccessible(true);
            start.invoke(channel,expire?500:10000);
            FutureTask<Boolean> ended=new FutureTask<>(()->{
                try{channel.receive();throw new AssertionError();}
                catch(SocketTimeoutException timeout){return true;}
                catch(IOException cancelled){return false;}
            });
            new Thread(ended).start();
            if(!expire){
                check(waiting.await(2,TimeUnit.SECONDS));
                channel.close();
            }
            check(ended.get(3,TimeUnit.SECONDS)==expire&&server.isClosed());
            refused(channel::receive);
        }
    }
    interface Attempt { void run() throws Exception; }
    private static void refused(Attempt attempt) throws Exception {
        try{attempt.run();throw new AssertionError();}catch(IOException expected){}
    }
    private static void addresses() throws Exception {
        check(SpacePairChannel.isPair(QR));
        check(!SpacePairChannel.isPair(null));
        for(String bad:new String[]{"",QR+" ",QR+"\n",QR.substring(1),BASE+"0",BASE+KEY+"00",
                "https://192.168.10.3:43210/"+KEY,"NOTES1:"+SpaceCode.fresh(),
                "NOTESPAIR1:192.168.10.3:443:"+KEY,"NOTESPAIR1:192.168.10.3:65536:"+KEY}){
            check(!SpacePairChannel.isPair(bad));
        }
        for(String host:new String[]{"localhost","private.invalid","192.168.10.3/path","192.168.10.3@10.0.0.1",
                "127.0.0.1","127.1","169.254.1.1","172.32.0.1","1.1.1.1","0.0.0.0","224.0.0.1",
                "192.168.10.256","192.168.010.3","[::1]","::ffff:192.168.10.3"}){
            check(!SpacePairChannel.isPair("NOTESPAIR1:"+host+":43210:"+KEY));
        }
        InetAddress local=InetAddress.getByName("192.168.10.2");
        InetAddress peer=new SpacePairChannel.Ticket(QR).address;
        SpacePairChannel.checkNetwork(local,24,peer);
        for(int prefix:new int[]{-1,0,8,15,30,31,32,33})
            refused(()->SpacePairChannel.checkNetwork(local,prefix,peer));
        for(String addr:new String[]{"192.168.11.3","192.168.10.0","192.168.10.255","10.0.0.1"}){
            InetAddress other=InetAddress.getByName(addr);
            refused(()->SpacePairChannel.checkNetwork(local,24,other));
        }
        SpaceCode code=new SpaceCode(SpaceCode.fresh());
        try(SpacePairChannel channel=new SpacePairChannel()){
            refused(()->channel.listen(InetAddress.getLoopbackAddress(),24));
            refused(()->channel.send(QR,peer,24,code,s->{throw new AssertionError();}));
            refused(()->channel.send(QR,local,30,code,s->{throw new AssertionError();}));
            boolean[] bound={false};
            refused(()->channel.send(QR,local,24,code,s->{
                check(!s.isConnected()&&!s.isBound());
                bound[0]=true;
                channel.close();
                check(s.isClosed());
            }));
            check(bound[0]);
            refused(()->channel.send(QR,local,24,code,s->{throw new AssertionError();}));
            refused(channel::receive);
        }
    }

    private static final class Recording extends FilterOutputStream {
        final ByteArrayOutputStream wire=new ByteArrayOutputStream();
        final boolean corrupt;
        Recording(Socket socket,boolean corrupt) throws IOException {
            super(socket.getOutputStream());
            this.corrupt=corrupt;
        }
        public void write(byte[] bytes,int off,int len) throws IOException {
            if(corrupt&&len>32){
                bytes=bytes.clone();
                bytes[off+len-1]^=1;
            }
            wire.write(bytes,off,len);
            out.write(bytes,off,len);
        }
    }

    private static void exchange(SpaceCode code,String clientQR,boolean corrupt) throws Exception {
        SpacePairChannel.Ticket server=new SpacePairChannel.Ticket(QR);
        SpacePairChannel.Ticket client=new SpacePairChannel.Ticket(clientQR);
        boolean valid=QR.equals(clientQR)&&!corrupt;
        InetAddress loop=InetAddress.getLoopbackAddress();
        try(ServerSocket listener=new ServerSocket(0,1,loop);
                Socket phone=new Socket(loop,listener.getLocalPort());Socket tv=listener.accept()){
            tv.setSoTimeout(2500);phone.setSoTimeout(2500);
            Recording down=new Recording(tv,false),up=new Recording(phone,corrupt);
            FutureTask<SpaceCode> received=new FutureTask<>(()->{
                try{return server.receive(tv.getInputStream(),down);}
                catch(IOException rejected){return null;}
                finally{tv.close();}
            });
            new Thread(received).start();
            try{
                if(valid)client.send(phone.getInputStream(),up,code);
                else refused(()->client.send(phone.getInputStream(),up,code));
            }finally{phone.close();}
            SpaceCode result=received.get(4,TimeUnit.SECONDS);
            if(!valid){
                check(result==null);
                if(!corrupt)check(up.wire.size()==0);
                return;
            }
            check(result!=null&&code.text.equals(result.text));
            check(!up.wire.toString(StandardCharsets.ISO_8859_1.name()).contains(code.text));
            byte[] toPhone=down.wire.toByteArray(),toTV=up.wire.toByteArray();
            // Neither side accepts an earlier session, even with the same QR secret.
            refused(()->server.receive(new ByteArrayInputStream(toTV),new ByteArrayOutputStream()));
            ByteArrayOutputStream sent=new ByteArrayOutputStream();
            refused(()->client.send(new ByteArrayInputStream(toPhone),sent,code));
            check(sent.size()==64);
        }
    }

    public static void main(String[] args) throws Exception {
        addresses();
        shutdown(false);
        shutdown(true);
        SpaceCode local=new SpaceCode(SpaceCode.fresh());
        exchange(local,QR,false);
        exchange(new SpaceCode("relay.example.org/"+SpaceCode.fresh()),QR,false);
        exchange(local,BASE+SpaceCode.hex(SpaceCode.random(32)),false);
        exchange(local,BASE.replace("43210","43211")+KEY,false);
        exchange(local,QR,true);
        System.out.println("OK pairing on loopback, local address policy, cancellation, expiry, tampering and replay");
    }
}
