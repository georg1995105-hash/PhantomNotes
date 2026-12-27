package pro.veor.notes;

import android.content.Context;
import android.net.*;
import java.io.IOException;
import java.net.*;
import java.util.*;

/** Actual connected private IPv4 Wi-Fi/Ethernet routes, shared by QR and LAN transport.
 * Never bind the process or route a remembered address through VPN/cellular. */
final class SpaceLanRoutes {
    static final class Route {
        final Network net; final InetAddress ip,broadcast; final int prefix; final boolean wifi;
        Route(Network n,LinkAddress a,boolean wifi)throws IOException{
            net=n;ip=a.getAddress();prefix=a.getPrefixLength();this.wifi=wifi;
            SpacePairChannel.checkNetwork(ip,prefix,ip);
            byte[] raw=ip.getAddress();int value=0;
            for(byte b:raw)value=(value<<8)|(b&255);
            int host=-1>>>prefix, end=value|host;
            broadcast=InetAddress.getByAddress(new byte[]{(byte)(end>>>24),(byte)(end>>>16),(byte)(end>>>8),(byte)end});
        }
        boolean contains(InetAddress peer){
            try{SpacePairChannel.checkNetwork(ip,prefix,peer);return true;}
            catch(IOException invalid){return false;}
        }
    }
    static List<Route> local(Context app){
        List<Route> result=new ArrayList<>();
        ConnectivityManager manager=app.getSystemService(ConnectivityManager.class);
        if(manager==null)return result;
        try{
            for(Network n:manager.getAllNetworks()){
                if(result.size()>=4)break;
                NetworkCapabilities caps=manager.getNetworkCapabilities(n);
                if(caps==null||caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)||
                   !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)||
                   !(caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)||caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)))continue;
                LinkProperties props=manager.getLinkProperties(n);
                if(props!=null)for(LinkAddress a:props.getLinkAddresses()){
                    if(!(a.getAddress() instanceof Inet4Address)||!a.getAddress().isSiteLocalAddress())continue;
                    try{result.add(new Route(n,a,caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)));break;}
                    catch(IOException unsupported){}
                }
            }
        }catch(RuntimeException ignored){}
        return result;
    }
    static Route forPeer(Context app,InetAddress peer){
        for(Route r:local(app))if(r.contains(peer))return r;
        return null;
    }
}
