package pro.veor.notes;
import java.util.Locale;
final class VoiceText {
 static String merge(String left,String right){left=left.trim();right=right.trim();if(right.isEmpty())return left;if(left.isEmpty())return right;String[] a=left.split("\\s+"),b=right.split("\\s+");for(int n=Math.min(a.length,b.length);n>=3;n--){boolean same=true;for(int j=0;j<n;j++)if(!word(a[a.length-n+j]).equals(word(b[j]))){same=false;break;}if(same){StringBuilder out=new StringBuilder(left);for(int j=n;j<b.length;j++)out.append(' ').append(b[j]);return out.toString();}}return left+" "+right;}
 private static String word(String s){return s.toLowerCase(Locale.ROOT).replaceAll("[^\\p{L}\\p{N}]","");}
}
