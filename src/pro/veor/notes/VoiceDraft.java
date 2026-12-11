package pro.veor.notes;
import java.util.Locale;
/** Recognition hypotheses may change; edits are authoritative and never overwritten. */
final class VoiceDraft {
 private String committed="",raw="",edited=null,baseline="";private String cached;
 private String previousSegment;
 private String undoBefore,undoAfter;
 void reset(){previousSegment=null;undoBefore=null;undoAfter=null;cached=null;committed="";raw="";edited=null;baseline="";}
 void partial(String value){String next=value==null?"":value;if(!raw.equals(next)){raw=next;cached=null;}}
 void userEdit(String value){previousSegment=null;undoBefore=null;undoAfter=null;edited=value;baseline=raw;cached=value;}
 String display(){if(cached!=null)return cached;String prefix=edited!=null?edited:committed;String combined=edited!=null?VoiceText.append(edited,VoiceText.punctuation(suffix(baseline,raw))):VoiceText.merge(committed,VoiceText.punctuation(raw));int keep=0;while(keep<prefix.length()&&keep<combined.length()&&prefix.charAt(keep)==combined.charAt(keep))keep++;cached=VoiceText.normalizeList(combined,keep);return cached;}
 // Only recognizer-confirmed, standalone phrases execute editing commands.
 String finish(String value){return finish(value,true);}
 String finish(String value,boolean confirmed){
  if(value!=null&&!value.isEmpty())partial(value);
  boolean finalPhrase=confirmed&&value!=null&&!value.trim().isEmpty();
  String literal=finalPhrase&&edited==null?VoiceCommands.literal(raw):null;
  if(literal!=null){raw=literal;cached=null;commit(display());return null;}
  VoiceCommands.Command command=finalPhrase&&edited==null?VoiceCommands.parse(raw):null;
  if(command!=null&&(!committed.isEmpty()||command.type==VoiceCommands.UNDO&&undoBefore!=null)){
   if(command.type==VoiceCommands.UNDO){
    if(undoBefore==null||!committed.startsWith(undoAfter)){commit(committed);return "Нет исправления для отмены";}
    String restored=VoiceText.append(undoBefore,committed.substring(undoAfter.length()));
    undoBefore=null;undoAfter=null;commit(restored);return "Исправление отменено";
   }
   String result=command.type==VoiceCommands.DELETE_LAST_SENTENCE?VoiceCommands.deleteLastSentence(committed):VoiceCommands.replace(committed,command);
   if(result==null){commit(committed);return "Не найден текст для исправления";}
   undoBefore=committed;undoAfter=result;commit(result);return command.type==VoiceCommands.DELETE_LAST_SENTENCE?"Последнее предложение удалено":"Текст исправлен";
  }
  // Partial results replace one another. Two complete consecutive segments
  // with identical speech are an intentional repetition, not an overlap.
  String segment=finalPhrase&&edited==null?raw.trim():null;
  if(segment!=null&&segment.equalsIgnoreCase(previousSegment))
   commit(VoiceText.normalizeList(VoiceText.append(committed,VoiceText.punctuation(raw)),committed.length()));
  else commit(display());
  previousSegment=segment;
  return null;
 }
 private void commit(String value){previousSegment=null;committed=value;raw="";edited=null;baseline="";cached=committed;}

 private static String suffix(String before,String after){
  if(before.trim().isEmpty())return after;
  String[] a=before.trim().split("\\s+"),b=after.trim().split("\\s+");if(after.trim().isEmpty())return "";
  // The recognizer can switch between "двадцать один" and "21".
  // Align equivalent number forms without rewriting the user's own text.
  int boundary=alignedPrefix(a,b);
  if(boundary<0)boundary=stableBoundary(a,b);
  StringBuilder result=new StringBuilder();for(int n=boundary;n<b.length;n++){if(result.length()>0)result.append(' ');result.append(b[n]);}return result.toString();
 }
 private static int alignedPrefix(String[] a,String[] b){
  int j=0;
  for(int i=0;i<a.length;i++,j++){
   if(j>=b.length)return -1;
   String left=word(a[i]),right=word(b[j]);
   if(left.equals(right))continue;
   if(i+1<a.length&&equalNumber(left+" "+word(a[i+1]),right))i++;
   else if(j+1<b.length&&equalNumber(right+" "+word(b[j+1]),left))j++;
   else return -1;
  }
  return j;
 }
 private static boolean equalNumber(String spoken,String digits){
  int n=VoiceText.numberOf(spoken);
  return n>=0&&Integer.toString(n).equals(digits);
 }
 private static int stableBoundary(String[] a,String[] b){
  // Locate the last stable words of the already displayed hypothesis near its old boundary.
  int boundary=Math.min(a.length,b.length);boolean found=false;
  for(int n=Math.min(3,a.length);n>=2&&!found;n--){int best=-1,dist=Integer.MAX_VALUE;for(int end=n;end<=b.length;end++){int d=Math.abs(end-a.length);if(d>3||d>=dist)continue;boolean match=true;for(int j=0;j<n;j++)if(!word(a[a.length-n+j]).equals(word(b[end-n+j]))){match=false;break;}if(match){best=end;dist=d;}}if(best>=0){boundary=best;found=true;}}
  return boundary;
 }
 private static String word(String s){return s.toLowerCase(Locale.ROOT).replaceAll("[^\\p{L}\\p{N}]","");}
}
