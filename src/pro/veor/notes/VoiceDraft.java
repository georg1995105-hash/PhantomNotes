package pro.veor.notes;
import java.util.Locale;
/** Recognition hypotheses may change; edits are authoritative and never overwritten. */
final class VoiceDraft {
 private String committed="",raw="",edited=null,baseline="";private String cached;
 void reset(){cached=null;committed="";raw="";edited=null;baseline="";}
 void partial(String value){String next=value==null?"":value;if(!raw.equals(next)){raw=next;cached=null;}}
 void userEdit(String value){edited=value;baseline=raw;cached=value;}
 String display(){if(cached!=null)return cached;String prefix=edited!=null?edited:committed;String combined=edited!=null?VoiceText.append(edited,VoiceText.punctuation(suffix(baseline,raw))):VoiceText.merge(committed,VoiceText.punctuation(raw));int keep=0;while(keep<prefix.length()&&keep<combined.length()&&prefix.charAt(keep)==combined.charAt(keep))keep++;cached=VoiceText.normalizeList(combined,keep);return cached;}
 void finish(String value){if(value!=null&&!value.isEmpty())partial(value);committed=display();raw="";edited=null;baseline="";cached=committed;}
 private static String suffix(String before,String after){
  if(before.trim().isEmpty())return after;
  String[] a=before.trim().split("\\s+"),b=after.trim().split("\\s+");if(after.trim().isEmpty())return "";
  // Locate the last stable words of the already displayed hypothesis near its old boundary.
  int boundary=Math.min(a.length,b.length);boolean found=false;
  for(int n=Math.min(3,a.length);n>=2&&!found;n--){int best=-1,dist=Integer.MAX_VALUE;for(int end=n;end<=b.length;end++){int d=Math.abs(end-a.length);if(d>3||d>=dist)continue;boolean match=true;for(int j=0;j<n;j++)if(!word(a[a.length-n+j]).equals(word(b[end-n+j]))){match=false;break;}if(match){best=end;dist=d;}}if(best>=0){boundary=best;found=true;}}
  if(!found&&b.length<=a.length)return "";StringBuilder result=new StringBuilder();for(int n=boundary;n<b.length;n++){if(result.length()>0)result.append(' ');result.append(b[n]);}return result.toString();
 }
 private static String word(String s){return s.toLowerCase(Locale.ROOT).replaceAll("[^\\p{L}\\p{N}]","");}
}
