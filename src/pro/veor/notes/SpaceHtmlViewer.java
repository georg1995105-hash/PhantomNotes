package pro.veor.notes;

import android.content.Context;
import android.graphics.Color;
import android.net.Uri;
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
    private final Uri root;
    private volatile byte[] document;
    private boolean closed;
    private final Runnable unavailable;

    static byte[] read(Context c,SpaceFile file)throws IOException{
        if(file.size>MAX_BYTES)throw new IOException("HTML preview exceeds the size limit");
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
            if(n==0||n>max-data.size())throw new IOException("Invalid or oversized HTML");
            data.write(buffer,0,n);
        }
    }

    SpaceHtmlViewer(Context host,byte[] source){this(host,source,()->{});}

    SpaceHtmlViewer(Context host,byte[] source,Runnable unavailable){
        super(host);
        this.unavailable=unavailable;
        document=source;
        root=Uri.parse("https://notes-preview.invalid/"+UUID.randomUUID()+"/index.html");
        setBackgroundColor(Color.WHITE);
        WebSettings settings=getSettings();
        settings.setAllowFileAccess(false);
        settings.setAllowContentAccess(false);
        settings.setAllowFileAccessFromFileURLs(false);
        settings.setAllowUniversalAccessFromFileURLs(false);
        settings.setBlockNetworkLoads(true);
        settings.setBlockNetworkImage(true);
        settings.setJavaScriptEnabled(true);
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
        setWebViewClient(new WebViewClient(){
            @Override public boolean shouldOverrideUrlLoading(WebView view,WebResourceRequest request){
                Uri target=request.getUrl();
                return !request.isForMainFrame()||target.getFragment()==null
                        ||!root.equals(target.buildUpon().fragment(null).build());
            }
            @Override public WebResourceResponse shouldInterceptRequest(WebView view,WebResourceRequest request){
                byte[] current=document;
                if(current!=null&&request.isForMainFrame()&&"GET".equals(request.getMethod())
                        &&root.equals(request.getUrl().buildUpon().fragment(null).build())){
                    Map<String,String> headers=new HashMap<>();
                    headers.put("Content-Security-Policy",POLICY);
                    headers.put("Cache-Control","no-store");
                    headers.put("Permissions-Policy","camera=(), microphone=(), geolocation=()");
                    headers.put("Referrer-Policy","no-referrer");
                    headers.put("X-Content-Type-Options","nosniff");
                    // Chromium can detect a BOM or HTML's declared charset when no encoding is forced.
                    return new WebResourceResponse("text/html",null,200,"OK",headers,
                            new ByteArrayInputStream(current));
                }
                return new WebResourceResponse("text/plain","utf-8",403,"Forbidden",
                        Collections.emptyMap(),new ByteArrayInputStream(new byte[0]));
            }
            @Override public void onReceivedError(WebView view,WebResourceRequest request,WebResourceError error){
                if(request.isForMainFrame())post(SpaceHtmlViewer.this::reportUnavailable);
            }
            @Override public boolean onRenderProcessGone(WebView view,RenderProcessGoneDetail detail){
                reportUnavailable();
                return true;
            }
        });
        loadUrl(root.toString());
    }

    private void reportUnavailable(){
        if(closed)return;
        close();
        unavailable.run();
    }

    void close(){
        if(closed)return;
        closed=true;
        document=null;
        if(getParent() instanceof ViewGroup)((ViewGroup)getParent()).removeView(this);
        stopLoading();
        destroy();
    }
}
