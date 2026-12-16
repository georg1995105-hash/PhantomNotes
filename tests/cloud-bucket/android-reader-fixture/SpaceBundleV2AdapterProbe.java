package pro.veor.notes;

import java.io.IOException;
import java.util.concurrent.atomic.AtomicBoolean;
import pro.veor.notes.cloudlab.BundleRangesV2Test;

/** Same adapter regression on a JVM and the disposable Android fixture. */
public final class SpaceBundleV2AdapterProbe {
    private SpaceBundleV2AdapterProbe(){}
    public static void verify(BundleRangesV2Test.BoundFixtureMember fixture,byte[] media)throws Exception{
        AtomicBoolean valid=new AtomicBoolean(true);
        AtomicBoolean online=new AtomicBoolean(true);
        // Even a defective factory that ignores the provided lease must not
        // return plaintext when the adapter knows that projection was revoked.
        SpaceBundleMemberRead route=new SpaceBundleMemberRead(fixture.member(),"test",valid::get,online::get,
            ignored->fixture.open(()->true));
        try(SpaceCloudCatalog.Session cached=route.open()){
            if(cached.read(0,1)[0]!=media[0])throw new AssertionError("Wrong adapter byte");
            int count=fixture.ranges();
            valid.set(false);deny(()->cached.read(0,1));deny(route::expectedHash);
            valid.set(true);deny(()->cached.read(0,1));
            if(fixture.ranges()!=count)throw new AssertionError("Revoked cache retried Range");
        }
        try(SpaceCloudCatalog.Session canceled=route.open()){
            int before=fixture.ranges();
            fixture.afterNextRange(()->valid.set(false));
            deny(()->canceled.read(0,1)); // Response arrived, before the adapter returned anything.
            valid.set(true);deny(()->canceled.read(0,1));
            if(fixture.ranges()!=before+1)throw new AssertionError("Canceled adapter retried Range");
        }
        online.set(false);
        int before=fixture.ranges();
        deny(route::open);deny(route::expectedHash);
        if(fixture.ranges()!=before)throw new AssertionError("Offline adapter attempted a Range");
    }
    private interface Checked {Object read()throws IOException;}
    private static void deny(Checked action)throws IOException{
        try{action.read();throw new AssertionError("Reader lease bypass");}catch(IOException expected){}
    }
}
