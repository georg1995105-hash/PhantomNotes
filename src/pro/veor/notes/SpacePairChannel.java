package pro.veor.notes;

import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.util.Arrays;
import java.util.Timer;
import java.util.TimerTask;
import javax.crypto.*;
import javax.crypto.spec.*;

/** One QR, one transfer. Blocking calls belong on a worker. close() also cancels pending I/O. */
final class SpacePairChannel implements Closeable {
    interface Binder { void bind(Socket socket) throws IOException; }

    private static final String PREFIX="NOTESPAIR1:";
    private static final int LIFETIME=120000, CONNECT=5000, EXCHANGE=6000;
    private ServerSocket listener;
    private Socket active;
    private Timer timer;
    private Ticket ticket;
    private int prefix;
    private boolean closed,expired,receiving;

    private static int ipv4(InetAddress address) throws IOException {
        if(!(address instanceof Inet4Address)||!address.isSiteLocalAddress())throw new IOException();
        int value=0;
        for(byte b:address.getAddress())value=(value<<8)|(b&255);
        return value;
    }

    // Restrict both ends to hosts on the same directly connected private IPv4 subnet.
    static void checkNetwork(InetAddress local,int prefix,InetAddress peer) throws IOException {
        int a=ipv4(local),b=ipv4(peer);
        int minimum=(a>>>24)==10?8:(a>>>24)==172?12:16;
        if(prefix<minimum||prefix>30)throw new IOException();
        int hosts=-1>>>prefix;
        if(((a^b)&~hosts)!=0||(a&hosts)==0||(a&hosts)==hosts||
                (b&hosts)==0||(b&hosts)==hosts)throw new IOException();
    }

    static boolean isPair(String qr){
        try{new Ticket(qr);return true;}catch(IOException invalid){return false;}
    }

    private synchronized void start(int timeout) throws IOException {
        if(closed||timer!=null)throw new IOException();
        timer=new Timer("Space pairing deadline",true);
        timer.schedule(new TimerTask(){
            public void run(){
                synchronized(SpacePairChannel.this){
                    if(!closed){expired=true;close();}
                }
            }
        },timeout);
    }

    synchronized String listen(InetAddress local,int prefix) throws IOException {
        checkNetwork(local,prefix,local);
        start(LIFETIME);
        try{
            listener=new ServerSocket();
            listener.bind(new InetSocketAddress(local,0),4);
            this.prefix=prefix;
            String qr=PREFIX+local.getHostAddress()+":"+listener.getLocalPort()+":"+SpaceCode.hex(SpaceCode.random(32));
            ticket=new Ticket(qr);
            return qr;
        }catch(IOException|RuntimeException failure){
            close();
            throw failure;
        }
    }

    private synchronized void checkOpen() throws IOException {
        if(expired)throw new SocketTimeoutException();
        if(closed)throw new IOException();
    }

    SpaceCode receive() throws IOException {
        final ServerSocket server;
        final Ticket invite;
        synchronized(this){
            checkOpen();
            if(ticket==null||receiving)throw new IOException();
            receiving=true;
            server=listener;
            invite=ticket;
        }
        try{
            while(true){
                final Socket socket=server.accept();
                TimerTask deadline=new TimerTask(){public void run(){quietClose(socket);}};
                try{
                    InetAddress peer=socket.getInetAddress();
                    checkNetwork(invite.address,prefix,peer);
                    if(invite.address.equals(peer))continue;
                    synchronized(this){
                        checkOpen();
                        active=socket;
                        timer.schedule(deadline,EXCHANGE);
                    }
                    SpaceCode result=invite.receive(socket.getInputStream(),socket.getOutputStream());
                    checkOpen();
                    return result;
                }catch(IOException invalid){
                    // A scan of the open port, a bad proof or a stalled client does not consume the QR.
                    checkOpen();
                }finally{
                    deadline.cancel();
                    quietClose(socket);
                    synchronized(this){active=null;}
                }
            }
        }catch(IOException failure){
            checkOpen();
            throw failure;
        }finally{close();}
    }

    void send(String qr,InetAddress local,int prefix,SpaceCode code) throws IOException {
        send(qr,local,prefix,code,null);
    }

    void send(String qr,InetAddress local,int prefix,SpaceCode code,Binder binder) throws IOException {
        Ticket invite=new Ticket(qr);
        checkNetwork(local,prefix,invite.address);
        if(local.equals(invite.address)||code==null)throw new IOException();
        start(CONNECT+EXCHANGE);
        try(Socket socket=new Socket()){
            synchronized(this){checkOpen();active=socket;}
            if(binder!=null)binder.bind(socket);
            socket.bind(new InetSocketAddress(local,0));
            socket.connect(new InetSocketAddress(invite.address,invite.port),CONNECT);
            invite.send(socket.getInputStream(),socket.getOutputStream(),code);
            checkOpen();
        }catch(IOException failure){
            checkOpen();
            throw failure;
        }finally{close();}
    }

    private static void quietClose(Closeable c){
        if(c!=null)try{c.close();}catch(IOException ignored){}
    }
    @Override public synchronized void close(){
        if(closed)return;
        closed=true;
        if(timer!=null)timer.cancel();
        quietClose(listener);
        quietClose(active);
        ticket=null;
    }

    /** Stream codec has no network access. The endpoint and protocol version are authenticated. */
    static final class Ticket {
        final InetAddress address;
        final int port;
        private final byte[] context;
        private final SecretKeySpec secret;
        private static final int PAYLOAD=192;

        Ticket(String qr) throws IOException {
            if(qr==null||qr.length()>100||!qr.startsWith(PREFIX))throw new IOException();
            String[] parts=qr.substring(PREFIX.length()).split(":",-1);
            if(parts.length!=3||!parts[1].matches("[1-9][0-9]{3,4}")||
                    !parts[2].matches("[0-9a-f]{64}"))throw new IOException();
            String[] octets=parts[0].split("\\.",-1);
            if(octets.length!=4)throw new IOException();
            byte[] raw=new byte[4];
            for(int i=0;i<4;i++){
                if(!octets[i].matches("0|[1-9][0-9]{0,2}"))throw new IOException();
                int n=Integer.parseInt(octets[i]);
                if(n>255)throw new IOException();
                raw[i]=(byte)n;
            }
            address=InetAddress.getByAddress(raw); // Never resolve a hostname supplied by the scanner.
            ipv4(address);
            port=Integer.parseInt(parts[1]);
            if(port<1024||port>65535)throw new IOException();
            context=SpaceCode.utf(PREFIX+parts[0]+":"+parts[1]+":");
            byte[] key=new byte[32];
            for(int i=0;i<key.length;i++)key[i]=(byte)Integer.parseInt(parts[2].substring(i*2,i*2+2),16);
            secret=new SecretKeySpec(key,"HmacSHA256");
            Arrays.fill(key,(byte)0);
        }

        private byte[] mac(int role,byte[]... fields) throws GeneralSecurityException {
            Mac m=Mac.getInstance("HmacSHA256");
            m.init(secret);
            m.update(context);
            m.update((byte)role);
            for(byte[] field:fields)m.update(field);
            return m.doFinal();
        }
        private static byte[] read(InputStream in,int length) throws IOException {
            byte[] result=new byte[length];
            new DataInputStream(in).readFully(result);
            return result;
        }
        private static void verify(InputStream in,byte[] expected) throws IOException {
            if(!MessageDigest.isEqual(expected,read(in,expected.length)))throw new IOException();
        }
        private Cipher cipher(int mode,byte[] tv,byte[] phone,byte[] iv) throws GeneralSecurityException {
            Cipher c=Cipher.getInstance("AES/GCM/NoPadding");
            c.init(mode,new SecretKeySpec(mac(4,tv,phone),"AES"),new GCMParameterSpec(128,iv));
            c.updateAAD(context);
            return c;
        }

        void send(InputStream in,OutputStream out,SpaceCode code) throws IOException {
            try{
                // No outbound bytes before a valid TV greeting. A recorded greeting alone
                // cannot unlock the code because the TV must also answer our fresh challenge.
                byte[] tv=read(in,32);
                verify(in,mac(1,tv));
                byte[] phone=SpaceCode.random(32);
                out.write(phone);out.write(mac(2,tv,phone));out.flush();
                verify(in,mac(3,tv,phone));
                byte[] data=SpaceCode.utf(code.text),plain=new byte[PAYLOAD],iv=SpaceCode.random(12);
                if(data.length>=PAYLOAD)throw new IOException();
                plain[0]=(byte)data.length;
                System.arraycopy(data,0,plain,1,data.length);
                byte[] sealed=cipher(Cipher.ENCRYPT_MODE,tv,phone,iv).doFinal(plain);
                out.write(iv);out.write(sealed);out.flush();
                verify(in,mac(5,tv,phone,iv,sealed));
            }catch(GeneralSecurityException invalid){throw new IOException();}
        }

        SpaceCode receive(InputStream in,OutputStream out) throws IOException {
            try{
                byte[] tv=SpaceCode.random(32);
                out.write(tv);out.write(mac(1,tv));out.flush();
                byte[] phone=read(in,32);
                verify(in,mac(2,tv,phone));
                out.write(mac(3,tv,phone));out.flush();
                byte[] iv=read(in,12),sealed=read(in,PAYLOAD+16);
                byte[] plain=cipher(Cipher.DECRYPT_MODE,tv,phone,iv).doFinal(sealed);
                int length=plain[0]&255;
                if(length==0||length>=PAYLOAD)throw new IOException();
                String raw=new String(plain,1,length,StandardCharsets.US_ASCII);
                SpaceCode result=new SpaceCode(raw);
                if(!raw.equals(result.text))throw new IOException();
                out.write(mac(5,tv,phone,iv,sealed));out.flush();
                return result;
            }catch(GeneralSecurityException|IllegalArgumentException invalid){throw new IOException();}
        }
    }
}
