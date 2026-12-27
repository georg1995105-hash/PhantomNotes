package pro.veor.notes;

import java.net.*;
import java.util.Arrays;

/** Pure parsing and proof validation only; real socket/HELLO A/B is a separate Android test. */
public class SpaceLanBeaconTest {
 public static void main(String[] args)throws Exception{
    SpaceCode group=new SpaceCode(SpaceCode.fresh()), outsider=new SpaceCode(SpaceCode.fresh());
    InetAddress source=InetAddress.getByAddress(new byte[]{(byte)192,(byte)168,31,2});
    InetAddress moved=InetAddress.getByAddress(new byte[]{(byte)192,(byte)168,31,3});
    String session=SpaceCode.id(),nonce=SpaceCode.id();
    byte[] query=SpaceLanBeacon.encode(group,true,session,49152,nonce,source);
    SpaceLanBeacon q=SpaceLanBeacon.decode(group,query,query.length,source);
    assert q!=null&&q.query&&q.session.equals(session)&&q.nonce.equals(nonce)&&q.port==49152;
    byte[] response=SpaceLanBeacon.encode(group,false,session,53233,SpaceCode.id(),moved);
    SpaceLanBeacon r=SpaceLanBeacon.decode(group,response,response.length,moved);
    assert r!=null&&!r.query&&r.port==53233;
    assert SpaceLanBeacon.decode(outsider,query,query.length,source)==null;
    assert SpaceLanBeacon.decode(group,query,query.length,moved)==null;
    byte[] tampered=query.clone();tampered[tampered.length-1]=(byte)(tampered[tampered.length-1]=='a'?'b':'a');
    assert SpaceLanBeacon.decode(group,tampered,tampered.length,source)==null;
    assert SpaceLanBeacon.decode(group,query,query.length-1,source)==null;
    assert SpaceLanBeacon.decode(group,Arrays.copyOf(query,161),161,source)==null;
    for(int port:new int[]{0,-1,65536})try{
       SpaceLanBeacon.encode(group,true,session,port,nonce,source);
       throw new AssertionError("Invalid port encoded");
    }catch(IllegalArgumentException expected){}
    assert SpaceLanBeacon.decode(group,query,query.length,InetAddress.getByAddress(new byte[]{8,8,8,8}))==null;
    // On-wire content is strictly an ephemeral session, listener port,
    // a nonce and HMAC; no group text, persistent identity, labels or paths.
    assert !new String(query,java.nio.charset.StandardCharsets.US_ASCII).contains(group.text);
    System.out.println("PASS: fixed LAN beacon q/r, moved address/port, source IP, group HMAC, tamper, malformed lengths and port");
 }
}
