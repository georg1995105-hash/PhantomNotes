package pro.veor.notes;

import java.net.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

/** Tiny group-authenticated ephemeral discovery hint; never a trust grant. */
final class SpaceLanBeacon {
    static final int MAX=160;
    private static final String MAGIC="NW1";
    final boolean query; final String session,nonce; final int port;
    SpaceLanBeacon(boolean query,String session,int port,String nonce){
        this.query=query;this.session=session;this.port=port;this.nonce=nonce;
    }
    private static boolean address(InetAddress a){return a instanceof Inet4Address&&a.isSiteLocalAddress();}
    private static String body(boolean query,String id,int port,String nonce){
        return MAGIC+":"+(query?"q":"r")+":"+id+":"+port+":"+nonce;
    }
    static byte[] encode(SpaceCode code,boolean query,String id,int port,String nonce,InetAddress source){
        if(!address(source)||!id.matches("[0-9a-f]{32}")||!nonce.matches("[0-9a-f]{32}")||port<1||port>65535)
            throw new IllegalArgumentException();
        String body=body(query,id,port,nonce);
        return SpaceCode.utf(body+":"+code.proof("notes-lan-beacon-v1:"+body+":"+source.getHostAddress()));
    }
    static SpaceLanBeacon decode(SpaceCode code,byte[] buffer,int length,InetAddress source){
        if(!address(source)||length<1||length>MAX||length>buffer.length)return null;
        String[] parts=new String(buffer,0,length,StandardCharsets.US_ASCII).split(":",-1);
        if(parts.length!=6||!MAGIC.equals(parts[0])||!("q".equals(parts[1])||"r".equals(parts[1]))||
           !parts[2].matches("[0-9a-f]{32}")||!parts[3].matches("[1-9][0-9]{0,4}")||
           !parts[4].matches("[0-9a-f]{32}")||!parts[5].matches("[0-9a-f]{64}"))return null;
        int port=Integer.parseInt(parts[3]);
        if(port>65535)return null;
        boolean query="q".equals(parts[1]);
        String text=body(query,parts[2],port,parts[4]);
        if(!MessageDigest.isEqual(SpaceCode.utf(parts[5]),
            SpaceCode.utf(code.proof("notes-lan-beacon-v1:"+text+":"+source.getHostAddress()))))return null;
        return new SpaceLanBeacon(query,parts[2],port,parts[4]);
    }
}
