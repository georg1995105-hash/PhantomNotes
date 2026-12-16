package pro.veor.notes.cloudlab;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import pro.veor.notes.cloudlab.CloudTransport.TimeoutRequest;

/** Optional, request-local observation. Never accepts URLs, names, credentials or response text. */
public final class CloudDiagnostic {
    public enum Target { S3, CDN }
    public enum ObjectKind { DATA, INDEX, METADATA, OTHER }
    public enum Stage { BEFORE_REQUEST, DNS, CONNECT, TLS, HEADERS, SEND, RESPONSE, REDIRECT, RECEIVE }

    public static final class Sample {
        public final TimeoutRequest operation;
        public final Target target;
        public final ObjectKind object;
        public final Stage stage;
        public final int bytes, http;
        public final long quietSeconds;
        Sample(Span span,int http){
            operation=span.operation;
            target=span.target;
            object=span.object;
            stage=span.stage;
            bytes=span.bytes;
            this.http=http;
            quietSeconds=TimeUnit.NANOSECONDS.toSeconds(Math.max(0,System.nanoTime()-span.changed));
        }
    }

    private final List<Span> calls=new ArrayList<>(8);
    private long verifiedCopyBytes;
    synchronized void confirmedCopy(int bytes){verifiedCopyBytes+=bytes;}
    /** Ciphertext bytes confirmed after a write in this lease, not files published. */
    public synchronized long verifiedCopyBytes(){return verifiedCopyBytes;}
    static ObjectKind classify(String path,boolean pack) {
        if(pack)return ObjectKind.DATA;
        int vault=path.indexOf('/',1); // after the bucket, never inside the CDN path
        if(vault<0||!path.startsWith("/space-v1/",vault))return ObjectKind.OTHER;
        int type=path.indexOf('/',vault+10);
        if(type<0)return ObjectKind.OTHER;
        if(path.startsWith("catalog/",type+1))return ObjectKind.INDEX;
        if(path.startsWith("meta/",type+1))return ObjectKind.METADATA;
        return ObjectKind.OTHER;
    }
    synchronized Span start(TimeoutRequest operation,boolean bulk,ObjectKind object){
        Span span=new Span(operation,bulk,object);
        calls.add(span);
        return span;
    }
    synchronized void finish(Span span){calls.remove(span);}
    public synchronized Sample active(){
        Span best=null;
        // Writing or the subsequent full verification is more useful than a
        // small neighboring request. Re-evaluate the live set on every read.
        for(Span span:calls)if(best==null||span.priority()>best.priority())best=span;
        return best==null?null:best.sample(0);
    }

    static final class Span {
        final TimeoutRequest operation;
        final boolean bulk;
        final ObjectKind object;
        private Target target=Target.S3;
        private Stage stage=Stage.BEFORE_REQUEST;
        private int bytes;
        private long changed=System.nanoTime();
        Span(TimeoutRequest operation,boolean bulk,ObjectKind object){this.operation=operation;this.bulk=bulk;this.object=object;}
        int priority(){
            return bulk?2:operation==TimeoutRequest.UPLOAD||operation==TimeoutRequest.VERIFY_PACK?1:0;
        }
        synchronized void phase(Stage stage){
            if(this.stage!=stage){
                changed=System.nanoTime();
                this.stage=stage;
            }
        }
        synchronized void redirect(){
            target=Target.CDN;
            bytes=0;
            phase(Stage.BEFORE_REQUEST);
        }
        synchronized void moved(int count){bytes+=count;changed=System.nanoTime();}
        synchronized void sent(long count){bytes=(int)Math.min(Integer.MAX_VALUE,Math.max(0,count));}
        synchronized Sample sample(int http){return new Sample(this,http);}
    }
}
