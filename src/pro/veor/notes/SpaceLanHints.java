package pro.veor.notes;

import android.content.Context;
import android.content.SharedPreferences;
import java.net.*;
import java.util.*;

/** Durable private, group-bound endpoint HINTS, not peer authorization. */
final class SpaceLanHints {
    private static final String STORE="space-lan-endpoints-v1";
    private static final int LIMIT=16;
    private final SharedPreferences prefs;
    private final String scope;
    SpaceLanHints(Context app,SpaceCode code){
        prefs=app.getSharedPreferences(STORE,Context.MODE_PRIVATE);
        scope=code.proof("known-direct-endpoints-v1");
        synchronized(SpaceLanHints.class){
            if(!scope.equals(prefs.getString("scope","")))
                prefs.edit().putString("scope",scope).remove("peers").commit();
        }
    }
    static synchronized void clear(Context app){
        // Keep only the preferred local listening port when changing/leaving a group.
        app.getSharedPreferences(STORE,Context.MODE_PRIVATE).edit().remove("scope").remove("peers").commit();
    }
    int preferred(){
        int p=prefs.getInt("port",0);return p>=1024&&p<=65535?p:0;
    }
    void localPort(int port){if(port>=1024&&port<=65535&&preferred()!=port)prefs.edit().putInt("port",port).commit();}
    static InetAddress ipv4(String raw){
        try{
            if(!raw.matches("[0-9]{1,3}(\\.[0-9]{1,3}){3}"))return null;
            String[] parts=raw.split("\\.");byte[] bytes=new byte[4];
            for(int i=0;i<4;i++){int b=Integer.parseInt(parts[i]);if(b>255)return null;bytes[i]=(byte)b;}
            InetAddress a=InetAddress.getByAddress(bytes);
            return a.isSiteLocalAddress()&&a.getHostAddress().equals(raw)?a:null;
        }catch(Exception invalid){return null;}
    }
    Map<String,InetSocketAddress> known(){synchronized(SpaceLanHints.class){
        Map<String,InetSocketAddress> result=new LinkedHashMap<>();
        if(!scope.equals(prefs.getString("scope","")))return result;
        for(String row:new TreeSet<>(prefs.getStringSet("peers",Collections.emptySet()))){
            if(result.size()>=LIMIT)break;
            String[] values=row.split(":",-1);
            if(values.length!=3||!values[0].matches("[0-9a-f]{32}")||!values[2].matches("[1-9][0-9]{0,4}"))continue;
            InetAddress ip=ipv4(values[1]);int port=Integer.parseInt(values[2]);
            if(ip!=null&&port<=65535)result.put(values[0],new InetSocketAddress(ip,port));
        }
        return result;
    }}
    void remember(String peer,InetSocketAddress endpoint){synchronized(SpaceLanHints.class){
        if(!scope.equals(prefs.getString("scope",""))||peer==null||!peer.matches("[0-9a-f]{32}")||endpoint==null||
           !(endpoint.getAddress() instanceof Inet4Address)||!endpoint.getAddress().isSiteLocalAddress()||endpoint.getPort()<1)return;
        Map<String,InetSocketAddress> rows=known();
        if(endpoint.equals(rows.get(peer)))return;
        if(!rows.containsKey(peer)&&rows.size()>=LIMIT)rows.remove(rows.keySet().iterator().next());
        rows.put(peer,endpoint);
        Set<String> text=new HashSet<>();
        for(Map.Entry<String,InetSocketAddress> row:rows.entrySet())text.add(row.getKey()+":"+row.getValue().getAddress().getHostAddress()+":"+row.getValue().getPort());
        // A confirmed same-peer hello, not discovery alone, makes the hint durable.
        prefs.edit().putStringSet("peers",text).commit();
    }}
}
