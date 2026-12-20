package pro.veor.notes;

import android.content.Context;
import android.graphics.Color;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.JsPromptResult;
import android.webkit.JsResult;
import android.webkit.PermissionRequest;
import android.webkit.RenderProcessGoneDetail;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/** Isolated, offline preview. Sharing and export continue to use the unchanged original. */
final class SpaceHtmlViewer extends WebView {
    // Limit only the embedded viewer, not export or browser opening.
    static final int MAX_BYTES=8*1024*1024;
    private static final String POLICY="sandbox allow-scripts; default-src 'none'; script-src 'unsafe-inline'; "
            +"style-src 'unsafe-inline'; img-src data: blob:; media-src data: blob:; font-src data:; "
            +"connect-src 'none'; form-action 'none'; base-uri 'none'; frame-src 'none'; object-src 'none'; "
            +"worker-src 'none'";
    private static final String PAIRED_STATIC_POLICY="sandbox; default-src 'none'; script-src 'none'; "
            +"style-src 'unsafe-inline'; img-src data:; font-src data:; connect-src 'none'; "
            +"form-action 'none'; base-uri 'none'; frame-src 'none'; object-src 'none'; worker-src 'none'";
    private final java.util.concurrent.atomic.AtomicBoolean pairedRevoked;
    private final Uri root;
    private final String mediaType;
    private volatile byte[] document;
    private final Handler ui=new Handler(Looper.getMainLooper());
    private final Runnable firstFrame,unavailable;
    private final int originalAccessibility,originalFocus;
    private final boolean originalTouchFocus;
    private boolean committed,finished,visualPending,presented,closed,failed;

    static final class PreviewLimit extends IOException {
        PreviewLimit(){super("HTML preview exceeds the size limit");}
    }

    static byte[] read(Context c,SpaceFile file)throws IOException{
        if(file.size>MAX_BYTES)throw new PreviewLimit();
        try(InputStream in=file.stream(c)){
            byte[] data=readView(in,MAX_BYTES);
            if(file.size>=0&&data.length!=file.size)throw new IOException("Incomplete HTML file");
            return data;
        }
    }

    static byte[] readView(InputStream in,int max)throws IOException{
        ByteArrayOutputStream data=new ByteArrayOutputStream();
        byte[] buffer=new byte[32*1024];
        while(true){
            if(Thread.currentThread().isInterrupted())throw new InterruptedIOException();
            int n=in.read(buffer,0,Math.min(buffer.length,max-data.size()+1));
            if(n<0)return data.toByteArray();
            if(n==0)throw new IOException("Reading HTML made no progress");
            if(n>max-data.size())throw new PreviewLimit();
            data.write(buffer,0,n);
        }
    }

    SpaceHtmlViewer(Context host,byte[] source,boolean xhtml,Runnable firstFrame,Runnable unavailable){
        this(host,source,xhtml,false,firstFrame,unavailable);
    }

    SpaceHtmlViewer(Context host,byte[] source,boolean xhtml,boolean localFormHandlers,Runnable firstFrame,Runnable unavailable){
        this(host,source,xhtml,localFormHandlers,null,firstFrame,unavailable);
    }

    /** Explicitly restricted mode; existing owner-local viewers keep their current behavior. */
    static SpaceHtmlViewer pairedStatic(Context host,byte[] source,boolean xhtml,
            java.util.concurrent.atomic.AtomicBoolean revoked,Runnable firstFrame,Runnable unavailable){
        if(revoked==null)throw new IllegalArgumentException("Paired HTML needs a revocable lifetime");
        return new SpaceHtmlViewer(host,source,xhtml,false,revoked,firstFrame,unavailable);
    }
    private SpaceHtmlViewer(Context host,byte[] source,boolean xhtml,boolean localFormHandlers,
            java.util.concurrent.atomic.AtomicBoolean pairedRevoked,Runnable firstFrame,Runnable unavailable){
        super(host);
        this.pairedRevoked=pairedRevoked;
        boolean paired=pairedRevoked!=null;
        // Submit events stay available to existing owner-local mockups only.
        final String policy=paired?PAIRED_STATIC_POLICY:localFormHandlers
                ?POLICY.replace("sandbox allow-scripts;","sandbox allow-scripts allow-forms;"):POLICY;
        this.firstFrame=firstFrame;
        this.unavailable=unavailable;
        document=source;
        mediaType=xhtml?"application/xhtml+xml":"text/html";
        root=Uri.parse((paired?"https://notes-paired-preview.invalid/":"https://notes-preview.invalid/")+UUID.randomUUID()+"/index."+(xhtml?"xhtml":"html"));
        // Keep Chromium's normal white canvas for pages that did not style it.
        // The native viewer covers this canvas until Chromium can draw the real page.
        setBackgroundColor(Color.WHITE);
        originalAccessibility=getImportantForAccessibility();
        originalFocus=getFocusable();
        originalTouchFocus=isFocusableInTouchMode();
        setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        setFocusableInTouchMode(false);
        setFocusable(false);
        WebSettings settings=getSettings();
        settings.setAllowFileAccess(false);
        settings.setAllowContentAccess(false);
        settings.setAllowFileAccessFromFileURLs(false);
        settings.setAllowUniversalAccessFromFileURLs(false);
        settings.setBlockNetworkLoads(true);
        settings.setBlockNetworkImage(true);
        settings.setJavaScriptEnabled(!paired);
        settings.setJavaScriptCanOpenWindowsAutomatically(false);
        settings.setSupportMultipleWindows(false);
        settings.setDomStorageEnabled(false);
        settings.setGeolocationEnabled(false);
        settings.setMediaPlaybackRequiresUserGesture(true);
        settings.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
        settings.setCacheMode(WebSettings.LOAD_NO_CACHE);
        // Preserve the document's own viewport and CSS sizes. Overview mode
        // shrinks wide pages on arrival; the legacy columns algorithm can
        // reflow authored widths. The user can still pan and pinch to zoom.
        settings.setUseWideViewPort(true);
        settings.setLoadWithOverviewMode(false);
        settings.setLayoutAlgorithm(WebSettings.LayoutAlgorithm.NORMAL);
        settings.setBuiltInZoomControls(true);
        settings.setDisplayZoomControls(false);
        setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS);
        setWebChromeClient(new WebChromeClient(){
            @Override public void onPermissionRequest(PermissionRequest request){request.deny();}
            @Override public boolean onJsAlert(WebView view,String url,String message,JsResult result){
                result.cancel();return true;
            }
            @Override public boolean onJsConfirm(WebView view,String url,String message,JsResult result){
                result.cancel();return true;
            }
            @Override public boolean onJsPrompt(WebView view,String url,String message,String value,JsPromptResult result){
                result.cancel();return true;
            }
            @Override public boolean onJsBeforeUnload(WebView view,String url,String message,JsResult result){
                result.confirm();return true;
            }
        });
        if(paired)setDownloadListener((url,agent,disposition,mime,length)->{});
        setWebViewClient(new WebViewClient(){
            @Override public boolean shouldOverrideUrlLoading(WebView view,WebResourceRequest request){
                Uri target=request.getUrl();
                return !accessCurrent()||!request.isForMainFrame()||target.getFragment()==null
                        ||!root.equals(target.buildUpon().fragment(null).build());
            }
            @Override public WebResourceResponse shouldInterceptRequest(WebView view,WebResourceRequest request){
                byte[] current=document;
                if(accessCurrent()&&current!=null&&request.isForMainFrame()&&"GET".equals(request.getMethod())
                        &&root.equals(request.getUrl().buildUpon().fragment(null).build())){
                    Map<String,String> headers=new HashMap<>();
                    headers.put("Content-Security-Policy",policy);
                    headers.put("Cache-Control","no-store");
                    headers.put("Permissions-Policy","camera=(), microphone=(), geolocation=()");
                    headers.put("Referrer-Policy","no-referrer");
                    headers.put("X-Content-Type-Options","nosniff");
                    if(paired)headers.put("X-DNS-Prefetch-Control","off");
                    // The paired cache validates UTF-8 only; owner-local viewing still allows charset detection.
                    return new WebResourceResponse(mediaType,paired?"utf-8":null,200,"OK",headers,
                            paired?pairedStream(current):new ByteArrayInputStream(current));
                }
                return new WebResourceResponse("text/plain","utf-8",403,"Forbidden",
                        Collections.emptyMap(),new ByteArrayInputStream(new byte[0]));
            }
            @Override public void onPageCommitVisible(WebView view,String url){
                if(isOriginal(url)){committed=true;requestFirstFrame();}
            }
            @Override public void onPageFinished(WebView view,String url){
                if(isOriginal(url)){finished=true;requestFirstFrame();}
            }
            @Override public void onReceivedError(WebView view,WebResourceRequest request,WebResourceError error){
                reportLoadError(request);
            }
            @Override public void onReceivedHttpError(WebView view,WebResourceRequest request,WebResourceResponse error){
                reportLoadError(request);
            }
            @Override public boolean onRenderProcessGone(WebView view,RenderProcessGoneDetail detail){
                reportUnavailable(true);
                return true;
            }
        });
    }

    // Called after the visible WebView is attached behind the native cover.
    void start(){if(accessCurrent())loadUrl(root.toString());}

    private boolean accessCurrent(){return pairedRevoked==null||!pairedRevoked.get();}

    private InputStream pairedStream(byte[] snapshot){
        // Keep the delegate private so InputStream's bulk APIs also pass through these gated reads.
        return new InputStream(){
            private final ByteArrayInputStream raw=new ByteArrayInputStream(snapshot);
            private boolean ended;
            @Override public synchronized int read(){
                if(ended||!accessCurrent())return -1;
                int value=raw.read();
                return accessCurrent()?value:-1;
            }
            @Override public synchronized int read(byte[] out,int offset,int size){
                if(ended||!accessCurrent())return size==0?0:-1;
                int count=raw.read(out,offset,size);
                if(accessCurrent())return count;
                if(count>0)java.util.Arrays.fill(out,offset,offset+count,(byte)0);
                return size==0?0:-1;
            }
            @Override public synchronized int available(){return !ended&&accessCurrent()?raw.available():0;}
            @Override public synchronized void close(){ended=true;}
        };
    }

    boolean presented(){return presented;}

    private boolean isOriginal(String url){
        return url!=null&&root.equals(Uri.parse(url).buildUpon().fragment(null).build());
    }

    @Override protected void onAttachedToWindow(){
        super.onAttachedToWindow();
        requestFirstFrame();
    }

    private void reportLoadError(WebResourceRequest request){
        if(!closed&&request.isForMainFrame()&&isOriginal(request.getUrl().toString())){
            failed=true;
            ui.post(()->reportUnavailable(false));
        }
    }

    private void requestFirstFrame(){
        if(closed||!accessCurrent()||failed||visualPending||!committed||!finished||!isAttachedToWindow())return;
        visualPending=true;
        try{
            // A navigation commit may precede the document's inline styles or scripts.
            // Finished alone does not guarantee their pixels. The next draw after this
            // visual callback is ready; remove the sibling cover in that same traversal.
            postVisualStateCallback(0,new VisualStateCallback(){
                @Override public void onComplete(long id){
                    if(closed||!accessCurrent()||failed)return;
                    presented=true;
                    setFocusable(originalFocus);
                    setFocusableInTouchMode(originalTouchFocus);
                    setImportantForAccessibility(originalAccessibility);
                    firstFrame.run();
                }
            });
        }catch(RuntimeException|LinkageError failure){
            reportUnavailable(false);
        }
    }

    private void reportUnavailable(boolean rendererGone){
        if(closed)return;
        close(rendererGone);
        unavailable.run();
    }

    void close(){close(false);}

    private void close(boolean rendererGone){
        if(closed)return;
        closed=true;
        document=null;
        ui.removeCallbacksAndMessages(null);
        if(getParent() instanceof ViewGroup)((ViewGroup)getParent()).removeView(this);
        // A dead render process makes this WebView unusable; detach and destroy
        // it, without trying to issue a new loading command to its renderer.
        if(!rendererGone)try{stopLoading();}catch(RuntimeException|LinkageError ignored){}
        try{destroy();}catch(RuntimeException|LinkageError ignored){}
    }
}
