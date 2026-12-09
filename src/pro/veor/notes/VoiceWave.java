package pro.veor.notes;
import android.content.Context;
import android.graphics.*;
import android.view.View;
final class VoiceWave extends View {
 private final float[] bars=new float[24];private final Paint paint=new Paint(3);private int at;private final int color;
 VoiceWave(Context c,int color){super(c);this.color=color;setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);}
 void setLevels(float[] values){System.arraycopy(values,0,bars,0,Math.min(values.length,bars.length));at=0;invalidate();}
 void level(float v){bars[at]=Math.max(0,Math.min(1,v));at=(at+1)%bars.length;invalidate();}
 @Override protected void onDraw(Canvas c){super.onDraw(c);float step=getWidth()/(float)bars.length;paint.setColor(color);paint.setStrokeCap(Paint.Cap.ROUND);paint.setStrokeWidth(Math.max(1,step*.42f));for(int i=0;i<bars.length;i++){float v=bars[(at+i)%bars.length];float h=Math.max(2,getHeight()*(.08f+v*.75f));float x=(i+.5f)*step;c.drawLine(x,(getHeight()-h)/2,x,(getHeight()+h)/2,paint);}}
}
