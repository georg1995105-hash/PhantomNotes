package pro.veor.notes;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Intent;
import android.os.Bundle;
import android.os.SystemClock;
import android.view.View;
import android.view.accessibility.AccessibilityNodeInfo;
import android.webkit.WebSettings;
import android.widget.FrameLayout;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

/** Instrument only in a disposable app on an Android emulator; all fixture content is synthetic. */
public final class PeerHtmlRendererCheck extends Instrumentation {
    public static final class Host extends Activity {}
    private static final String DOCUMENT="<!doctype html><meta name='viewport' content='width=device-width'>"
        +"<style>body{margin:0}a{display:block;padding:18px}article{min-height:1100px;background:#d6e8ed}</style>"
        +"<a href='#destination'>Synthetic jump link</a><article>Synthetic visible article</article>"
        +"<h2 id='destination'>Synthetic anchor destination</h2>"
        +"<script>document.body.setAttribute('data-local-proof','1')</script>";
    private static void need(boolean ok,String message){if(!ok)throw new AssertionError(message);}
    private static void await(java.util.function.BooleanSupplier ready,String why){
        long end=SystemClock.uptimeMillis()+12000;
        while(SystemClock.uptimeMillis()<end){
            if(ready.getAsBoolean())return;
            SystemClock.sleep(70);
        }
        throw new AssertionError(why);
    }
    @Override public void onCreate(Bundle b){super.onCreate(b);start();}
    @Override public void onStart(){
        try{
            Activity home=startActivitySync(new Intent(getTargetContext(),Host.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            byte[] fixture=DOCUMENT.getBytes(StandardCharsets.UTF_8);
            AtomicBoolean localReady=new AtomicBoolean(),localJs=new AtomicBoolean();
            FrameLayout[] frame={null};
            SpaceHtmlViewer[] local={null};
            runOnMainSync(()->{
                frame[0]=new FrameLayout(home);home.setContentView(frame[0]);
                local[0]=new SpaceHtmlViewer(home,fixture,false,()->localReady.set(true),()->{});
                frame[0].addView(local[0],new FrameLayout.LayoutParams(-1,-1));
                local[0].start();
            });
            await(localReady::get,"Owner-local page did not paint");
            runOnMainSync(()->{
                need(local[0].getSettings().getJavaScriptEnabled(),"Owner-local JS was disabled");
                local[0].evaluateJavascript("document.body.getAttribute('data-local-proof')",
                    value->localJs.set("\"1\"".equals(value)));
            });
            await(localJs::get,"Owner-local inline script no longer worked");

            PeerHtmlPreview[] remote={null};
            SpaceHtmlViewer[] surface={null};
            runOnMainSync(()->{
                local[0].close();
                remote[0]=new PeerHtmlPreview(home,fixture,false);
                frame[0].addView(remote[0],new FrameLayout.LayoutParams(-1,-1));
                surface[0]=(SpaceHtmlViewer)remote[0].getChildAt(0);
                WebSettings s=surface[0].getSettings();
                need(!s.getJavaScriptEnabled()&&!s.getAllowFileAccess()&&!s.getAllowContentAccess()
                    &&s.getBlockNetworkLoads()&&!s.getDomStorageEnabled(),"Paired preview loosened capability");
            });
            await(()->{
                AtomicBoolean ready=new AtomicBoolean();
                runOnMainSync(()->ready.set(surface[0].presented()&&surface[0].canScrollVertically(1)));
                return ready.get();
            },"Paired page did not lay out or allow scrolling");
            await(()->{
                AccessibilityNodeInfo hierarchy=getUiAutomation().getRootInActiveWindow();
                List<AccessibilityNodeInfo> links=hierarchy==null?java.util.Collections.emptyList():
                    hierarchy.findAccessibilityNodeInfosByText("Synthetic jump link");
                for(AccessibilityNodeInfo link:links)if(link.performAction(AccessibilityNodeInfo.ACTION_CLICK))return true;
                return false;
            },"Synthetic in-document link is not actionable");
            await(()->{
                AtomicBoolean scrolled=new AtomicBoolean();
                runOnMainSync(()->scrolled.set(surface[0].getUrl()!=null
                    &&surface[0].getUrl().endsWith("#destination")&&surface[0].getScrollY()>0));
                return scrolled.get();
            },"In-document anchor did not scroll");
            remote[0].close(); // Revoke from outside the main thread.
            waitForIdleSync();
            runOnMainSync(()->need(remote[0].getVisibility()==View.GONE&&remote[0].getChildCount()==0,
                "Revoked preview remained visible"));
            Bundle result=new Bundle();result.putString("stream","Paired HTML synthetic check passed\n");
            finish(Activity.RESULT_OK,result);
        }catch(Throwable failed){
            Bundle result=new Bundle();result.putString("stream","Paired HTML synthetic check failed: "+failed+"\n");
            finish(Activity.RESULT_CANCELED,result);
        }
    }
}
