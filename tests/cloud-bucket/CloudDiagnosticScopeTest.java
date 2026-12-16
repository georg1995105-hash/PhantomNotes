package pro.veor.notes;

import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

final class CloudDiagnosticScopeTest {
    private static void must(boolean yes,String message){if(!yes)throw new AssertionError(message);}
    private static CloudDiagnosticScope<Integer> scope(Integer route){
        return new CloudDiagnosticScope<>("profile-a","policy-a","auto-a",route,7);
    }

    public static void main(String[] args){
        Integer wifi=401,vpn=402,captive=403;
        must(scope(wifi).matches(scope(Integer.valueOf("401"))),"same Android-style value identity was lost");
        must(!scope(wifi).matches(scope(vpn))&&!scope(vpn).matches(scope(wifi)),"note crosses Wi-Fi/VPN");
        must(!scope(null).matches(scope(wifi)),"no-route note survives an eligible connection");
        must(!scope(captive).matches(scope(null))&&!scope(captive).matches(scope(wifi)),"raw ineligible route leaks old verdict");
        must(!scope(wifi).matches(new CloudDiagnosticScope<>("profile-b","policy-a","auto-a",wifi,7)),"cross-profile note");
        must(!scope(wifi).matches(new CloudDiagnosticScope<>("profile-a","policy-b","auto-a",wifi,7)),"cross-policy note");
        must(!scope(wifi).matches(new CloudDiagnosticScope<>("profile-a","policy-a","auto-b",wifi,7)),"cross-auto policy note");
        must(!scope(wifi).matches(new CloudDiagnosticScope<>("profile-a","policy-a","auto-a",wifi,8)),"old manual note survives new automatic batch");

        AtomicInteger subscribed=new AtomicInteger(),unsubscribed=new AtomicInteger(),rerendered=new AtomicInteger();
        AtomicReference<Consumer<Integer>> callback=new AtomicReference<>();
        AtomicReference<CloudDiagnosticScope<Integer>> note=new AtomicReference<>(scope(wifi));
        CloudDiagnosticScope.Watch<Integer> watch=new CloudDiagnosticScope.Watch<>(event->{
            subscribed.incrementAndGet();callback.set(event);return unsubscribed::incrementAndGet;
        },lost->{
            rerendered.incrementAndGet();
            CloudDiagnosticScope<Integer> active=note.get();
            if(active!=null&&active.loses(lost))note.set(null);
        });
        callback.get().accept(vpn);
        must(note.get()!=null,"another route loss invalidated current attempt");
        callback.get().accept(wifi);
        callback.get().accept(null); // new network is available, even if Wi-Fi comes back
        must(note.get()==null&&rerendered.get()==3,"loss did not retire the attempt and redraw");
        watch.close();watch.close();
        callback.get().accept(wifi);
        must(subscribed.get()==1&&unsubscribed.get()==1&&rerendered.get()==3,"listener leaked after close or unregistered twice");
        System.out.println("PASS: actual route/generation/epochs and new batch isolate local diagnostics; loss retires, close unregisters, late events ignored");
    }
}
