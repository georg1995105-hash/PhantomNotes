package pro.veor.notes;
import android.content.Context;
import android.os.Build;
import java.io.*;
final class SpaceLocalAutoShareCheck {
    private static void check(boolean ok,String label){if(!ok)throw new AssertionError(label);}
    private static SpaceWire.Link greet(SpaceHub h,boolean direct)throws IOException{
        SpaceWire.Link l=new SpaceWire.Link();l.direct=direct;
        ByteArrayOutputStream data=new ByteArrayOutputStream();
        try(DataOutputStream d=new DataOutputStream(data)){
            d.writeByte(1);d.writeUTF(SpaceCode.id());d.writeUTF("Synthetic peer");
            d.writeUTF(SpaceCode.id());d.writeByte(2);
        }
        h.message(l,data.toByteArray());
        return l;
    }
    public static void main(String[] args)throws Exception{
        SpaceHub h=SpaceHub.get(new Context());
        h.change(SpaceCode.fresh());
        check(!h.automatic(),"A QR screen without a peer must not broaden read access");
        greet(h,false);
        check(!h.automatic(),"A relay hello must not enable auto share");
        greet(h,true);
        check(h.automatic()&&!h.autoWritable(),"Direct authenticated hello enables read only");
        h.exchange(false);
        h.refresh();
        check(!h.enabled(),"Discovery or refresh must not restart OFF");
        h.automatic(false);
        h.exchange(true);
        check(h.automatic(),"Previously authenticated group should restore on explicit ON");
        h.automatic(false);
        h.change("relay.example.org/"+SpaceCode.fresh());
        greet(h,true);
        check(!h.automatic(),"Group with relay address must not expand file access");
        h.change(SpaceCode.fresh());
        Build.VERSION.SDK_INT=28;
        greet(h,true);
        check(!h.automatic(),"Android permission is required");
        Build.VERSION.SDK_INT=35;
        h.refresh();
        check(h.automatic()&&!h.autoWritable(),"Permission after pairing activates read only");
        System.out.println("PASS: QR alone, relay, authenticated LAN, OFF, explicit ON, scoped group, permission and read-only");
        System.exit(0);
    }
}
