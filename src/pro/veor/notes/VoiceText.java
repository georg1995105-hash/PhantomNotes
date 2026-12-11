package pro.veor.notes;
import java.util.*;
final class VoiceText {
 private static final String[][] COMMANDS={{"точка с запятой",";"},{"вопросительный знак","?"},{"восклицательный знак","!"},{"новая строка","\n"},{"вниз","\n"},{"открыть скобку","("},{"закрыть скобку",")"},{"двоеточие",":"},{"запятая",","},{"точка","."},{"тире","—"}};
 private static final String[] ONES={"ноль","один","два","три","четыре","пять","шесть","семь","восемь","девять","десять","одиннадцать","двенадцать","тринадцать","четырнадцать","пятнадцать","шестнадцать","семнадцать","восемнадцать","девятнадцать"};
 private static final String[] TENS={"","","двадцать","тридцать","сорок","пятьдесят","шестьдесят","семьдесят","восемьдесят","девяносто"};
 private static final Map<String,Integer> NUMBERS=makeNumbers();
 private static Map<String,Integer> makeNumbers(){Map<String,Integer> m=new HashMap<>();for(int j=0;j<ONES.length;j++)m.put(ONES[j],j);for(int j=2;j<TENS.length;j++){m.put(TENS[j],j*10);for(int k=1;k<10;k++)m.put(TENS[j]+" "+ONES[k],j*10+k);}m.put("одна",1);m.put("две",2);m.put("сто",100);return Collections.unmodifiableMap(m);}
 private static final String[] POINT_WORDS={"зрения","доступа","отсчета","отсчёта","опоры","роста","кипения","плавления","на карте","выдачи","назначения","продаж","сборки","входа","выхода","старта","невозврата","пересечения","восстановления","на экране"};
 static String append(String left,String right){if(right.isEmpty())return left;if(left.isEmpty())return right;if(Character.isWhitespace(left.charAt(left.length()-1))||Character.isWhitespace(right.charAt(0))||".,!?;:)]»".indexOf(right.charAt(0))>=0||"([«".indexOf(left.charAt(left.length()-1))>=0)return left+right;return left+" "+right;}
 static String merge(String left,String right){if(right.isEmpty())return left;if(left.isEmpty())return right;if(right.charAt(0)=='.'){int start=left.lastIndexOf('\n')+1;int number=numberOf(left.substring(start).trim());if(number>=0)return left.substring(0,start)+number+right;}if(right.charAt(0)=='\n'||left.charAt(left.length()-1)=='\n'||right.trim().isEmpty()||left.trim().isEmpty())return append(left,right);String[] a=left.trim().split("\\s+"),b=right.trim().split("\\s+");if(b.length>=3&&left.endsWith(right))return left;if(a.length>=3&&right.startsWith(left))return right;for(int n=Math.min(32,Math.min(a.length,b.length));n>=3;n--){boolean same=true;for(int j=0;j<n;j++)if(!word(a[a.length-n+j]).equals(word(b[j]))){same=false;break;}if(same){String out=left;for(int j=n;j<b.length;j++)out=append(out,b[j]);return out;}}return append(left,right);}
 // Android uses ICU regex rather than the desktop JDK. Parse Russian commands directly
 // with Unicode-aware character boundaries; no unsupported embedded regex flags.
 static String punctuation(String text){
  if(text==null||text.isEmpty())return "";
  text=text.trim();
  StringBuilder out=new StringBuilder(text.length());
  int capitalize=-1;
  scan:for(int at=0;at<text.length();){
   if(wordChar(text.charAt(at))&&(at==0||!wordChar(text.charAt(at-1)))){
    int endNumber=numberMarker(text,at,out);
    if(endNumber>=0){at=endNumber;continue;}
    for(String[] command:COMMANDS){
     int end=match(text,at,command[0]);
     if(end<0||mention(text,at))continue;
     if(command[0].equals("вниз")&&direction(text,at,end))continue;
     if(command[0].equals("точка")){
      if(ordinaryPoint(text,end))continue;
      int domain=domainEnd(text,at,end,out);
      if(domain>=0){at=domain;continue scan;}
     }
     String mark=command[1];
     if(mark.equals("\n")&&end<text.length()&&".,".indexOf(text.charAt(end))>=0)end++;
     if(".,?!:;".contains(mark)&&end<text.length()&&text.charAt(end)==mark.charAt(0))end++;
     out.append(mark);
     if(".!?".contains(mark)){
      int next=skipSpace(text,end);
      if(next>end&&next<text.length()&&russianLower(text.charAt(next)))capitalize=next;
     }
     at=end;continue scan;
    }
   }
   char c=text.charAt(at);
   out.append(at==capitalize?Character.toUpperCase(c):c);
   at++;
  }
  return out.toString().replaceAll("[ \\t]+([.,!?;:)])","$1").replaceAll("\\([ \\t]+","(")
   .replaceAll("[ \\t]*\\n[ \\t]*","\n").replaceAll("[ \\t]*(—)[ \\t]*"," $1 ").replaceAll("[ \\t]+"," ");
 }
 private static boolean mention(String text,int at){
  if(at>0&&"«„“\"".indexOf(text.charAt(at-1))>=0)return true;
  switch(previousWord(text,at).toLowerCase(Locale.ROOT)){
   case "слово":case "команда":case "символ":case "знак":case "нужна":case "нужно":
   case "нужен":case "пропущены":case "пропущена":case "пропущено":case "пропущен":
   case "лишняя":case "лишнее":case "лишний":case "ставится":case "стоит":return true;
   default:return false;
  }
 }
 private static int domainEnd(String text,int at,int end,StringBuilder out){
  if(previousWord(text,at).isEmpty())return -1;
  int start=skipSpace(text,end),last=wordEnd(text,start);
  String suffix=text.substring(start,last).toLowerCase(Locale.ROOT);
  switch(suffix){
   case "ру":suffix="ru";break;
   case "ком":suffix="com";break;
   case "ru":case "com":case "рф":case "net":case "org":case "pro":case "io":break;
   default:return -1;
  }
  while(out.length()>0&&out.charAt(out.length()-1)==' ')out.setLength(out.length()-1);
  out.append('.').append(suffix);
  return last;
 }
 private static boolean russianLower(char c){return c>='а'&&c<='я'||c=='ё';}
 // Keep the command for lists ("хлеб вниз молоко") and standalone speech.
 private static boolean direction(String text,int at,int end){
  String previous=previousWord(text,at).toLowerCase(Locale.ROOT);
  switch(previous){
   case "спустился":case "спустилась":case "спустились":case "смотрю":case "смотрит":
   case "смотрел":case "посмотрел":case "посмотрела":case "иду":case "идём":case "идем":
   case "пошла":case "пошёл":case "пошел":case "пошли":case "идёт":case "идет":
   case "движение":case "сверху":case "вверх":case "стрелка":case "головой":
   case "прокрути":case "листай":case "страницу":case "спустись":case "посмотри":
   case "смотри":case "взгляд":case "летит":case "падает":case "ушла":return true;
  }
  int next=skipSpace(text,end);
  return match(text,next,"по")>=0||match(text,next,"до конца")>=0||match(text,next,"головой")>=0;
 }
 static int numberOf(String s){Integer n=NUMBERS.get(s.toLowerCase(Locale.ROOT).trim());return n==null?-1:n;}
 private static boolean lineStart(StringBuilder out){for(int j=out.length()-1;j>=0;j--){char c=out.charAt(j);if(c=='\n')return true;if(!Character.isWhitespace(c))return false;}return true;}
 private static int skipSpace(String text,int at){while(at<text.length()&&Character.isWhitespace(text.charAt(at)))at++;return at;}
 private static int wordEnd(String text,int at){while(at<text.length()&&wordChar(text.charAt(at)))at++;return at;}
 // A sequence of numbers separated by spoken dots is a version, date
 // or address. Preserve leading zeros and do not treat it as a list.
 private static String digits(String token){
  if(token.isEmpty())return null;
  for(int i=0;i<token.length();i++)if(!Character.isDigit(token.charAt(i))){
   int n=numberOf(token);
   return n<0?null:Integer.toString(n);
  }
  return token;
 }
 private static int numberMarker(String text,int start,StringBuilder out){
  int end=wordEnd(text,start);
  String first=text.substring(start,end),value=digits(first);
  if(value==null)return -1;
  boolean spoken=!Character.isDigit(first.charAt(0));
  int second=skipSpace(text,end);
  if(spoken&&second>end&&second<text.length()){
   int last=wordEnd(text,second);
   int combined=numberOf(first+" "+text.substring(second,last));
   if(combined>=0){value=Integer.toString(combined);end=last;}
  }
  int next=skipSpace(text,end);
  int dot=match(text,next,"точка");
  int comma=match(text,next,"запятая");
  if(next>end&&(dot>=0||comma>=0)){
   int command=dot>=0?dot:comma;
   int right=skipSpace(text,command);
   if(right>command&&digits(text.substring(right,wordEnd(text,right)))!=null){
    out.append(value).append(dot>=0?'.':',');
    return right;
   }
   if(spoken&&dot>=0&&match(text,next,"точка с запятой")<0&&!ordinaryPoint(text,dot)){
    if(dot<text.length()&&text.charAt(dot)=='.')dot++;
    out.append(value).append('.');
    return dot;
   }
  }
  // Finish the final spoken component of a numeric chain.
  if(spoken&&out.length()>=2&&".,".indexOf(out.charAt(out.length()-1))>=0
    &&Character.isDigit(out.charAt(out.length()-2))&&start>0&&Character.isWhitespace(text.charAt(start-1))){
   out.append(value);return end;
  }
  if(spoken&&next<text.length()&&text.charAt(next)=='.'){
   int number=Integer.parseInt(value);
   if(lineStart(out)||number>1&&lastListNumber(out)==number-1){
    out.append(value).append('.');return next+1;
   }
  }
  return -1;
 }
 // Only a line-start marker starts a list; subsequent consecutive markers go to new lines.
 private static int markerEnd(CharSequence text,int at){if(at<0||at>=text.length()||text.charAt(at)<'0'||text.charAt(at)>'9'||at>0&&!Character.isWhitespace(text.charAt(at-1)))return -1;int j=at;while(j<text.length()&&text.charAt(j)>='0'&&text.charAt(j)<='9'&&j-at<3)j++;if(j==text.length()||text.charAt(j)!='.'||j+1<text.length()&&Character.isDigit(text.charAt(j+1)))return -1;return j;}
 private static int markerValue(CharSequence text,int at,int end){int n=0;for(int j=at;j<end;j++)n=n*10+text.charAt(j)-'0';return n>=1&&n<=100?n:0;}
 private static int lastListNumber(CharSequence text){int last=0;boolean start=true;for(int i=0;i<text.length();i++){char c=text.charAt(i);int end=markerEnd(text,i);if(end>=0){int n=markerValue(text,i,end);if(n>0&&(start||last>0&&n==last+1)){last=n;i=end;start=false;continue;}}if(c=='\n')start=true;else if(!Character.isWhitespace(c))start=false;}return last;}
 static String normalizeList(String text,int protectedPrefix){StringBuilder out=new StringBuilder(text.length()+16);int last=0;boolean start=true;for(int i=0;i<text.length();){char c=text.charAt(i);int end=markerEnd(text,i);if(end>=0){int n=markerValue(text,i,end);boolean sequential=last>0&&n==last+1;if(n>0&&(start||sequential)){last=n;if(i>=protectedPrefix){if(!start&&sequential){while(out.length()>protectedPrefix&&out.charAt(out.length()-1)==' ')out.setLength(out.length()-1);out.append('\n');}out.append(n).append('.');i=end+1;while(i<text.length()&&(text.charAt(i)==' '||text.charAt(i)=='\t'))i++;if(i<text.length()&&text.charAt(i)!='\n')out.append(' ');start=false;continue;}else{out.append(text,i,end+1);i=end+1;start=false;continue;}}}out.append(c);i++;if(c=='\n')start=true;else if(!Character.isWhitespace(c))start=false;}return out.toString();}
 private static boolean wordChar(char c){return Character.isLetterOrDigit(c)||c=='_';}
 // Called for each keyword on every partial result. Avoid splitting the
 // same phrases into temporary arrays for every word of the transcript.
 private static int match(String text,int start,String phrase){
  int at=start;
  for(int offset=0;offset<phrase.length();){
   int space=phrase.indexOf(' ',offset);
   int length=(space<0?phrase.length():space)-offset;
   if(!text.regionMatches(true,at,phrase,offset,length))return -1;
   at+=length;
   if(space<0)return at<text.length()&&wordChar(text.charAt(at))?-1:at;
   int next=skipSpace(text,at);
   if(next==at)return -1;
   at=next;
   offset=space+1;
  }
  return -1;
 }
 private static boolean ordinaryPoint(String text,int end){while(end<text.length()&&Character.isWhitespace(text.charAt(end)))end++;for(String word:POINT_WORDS)if(match(text,end,word)>=0)return true;return false;}
 private static String previousWord(String text,int at){int end=at;while(end>0&&Character.isWhitespace(text.charAt(end-1)))end--;int start=end;while(start>0&&wordChar(text.charAt(start-1)))start--;return text.substring(start,end);}
 private static String word(String s){StringBuilder b=new StringBuilder();for(int i=0;i<s.length();i++){char c=s.charAt(i);if(Character.isLetterOrDigit(c))b.append(c);}return b.toString().toLowerCase(Locale.ROOT);}
}
