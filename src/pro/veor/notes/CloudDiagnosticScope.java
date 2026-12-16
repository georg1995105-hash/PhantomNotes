package pro.veor.notes;

import java.util.Objects;
import java.util.function.Consumer;
import java.util.function.Function;

/** In-memory identity for local diagnostics only. No account, object or network address. */
final class CloudDiagnosticScope<N> {
    private final String generation,networkEpoch,automaticEpoch;
    private final N route;
    private final long run;
    CloudDiagnosticScope(String generation,String networkEpoch,String automaticEpoch,N route,long run){
        this.generation=generation;this.networkEpoch=networkEpoch;this.automaticEpoch=automaticEpoch;
        this.route=route;this.run=run;
    }
    boolean matches(CloudDiagnosticScope<N> current){
        return current!=null&&run==current.run&&generation.equals(current.generation)
            &&networkEpoch.equals(current.networkEpoch)&&automaticEpoch.equals(current.automaticEpoch)
            &&Objects.equals(route,current.route);
    }
    boolean loses(N old){return old!=null&&old.equals(route);}

    /** One screen-owned, passive listener. Late and repeated callbacks are safe. */
    static final class Watch<N> implements AutoCloseable {
        private Consumer<N> redraw;
        private final Runnable unsubscribe;
        Watch(Function<Consumer<N>,Runnable> subscribe,Consumer<N> redraw){
            this.redraw=redraw;
            unsubscribe=subscribe.apply(this::changed);
        }
        private synchronized void changed(N lost){if(redraw!=null)redraw.accept(lost);}
        @Override public void close(){
            synchronized(this){if(redraw==null)return;redraw=null;}
            unsubscribe.run();
        }
    }
}
