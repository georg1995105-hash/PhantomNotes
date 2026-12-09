package pro.veor.notes;
import java.util.Locale;
final class VoiceText {
 static String append(String left,String right){if(right.isEmpty())return left;if(left.isEmpty())return right;if(Character.isWhitespace(left.charAt(left.length()-1))||Character.isWhitespace(right.charAt(0))||".,!?;:)]»".indexOf(right.charAt(0))>=0||"([«".indexOf(left.charAt(left.length()-1))>=0)return left+right;return left+" "+right;}
 static String merge(String left,String right){if(right.isEmpty())return left;if(left.isEmpty())return right;if(right.trim().isEmpty()||left.trim().isEmpty())return append(left,right);String[] a=left.trim().split("\\s+"),b=right.trim().split("\\s+");for(int n=Math.min(a.length,b.length);n>=3;n--){boolean same=true;for(int j=0;j<n;j++)if(!word(a[a.length-n+j]).equals(word(b[j]))){same=false;break;}if(same){String out=left;for(int j=n;j<b.length;j++)out=append(out,b[j]);return out;}}return append(left,right);}
 static String punctuation(String text){if(text==null||text.isEmpty())return "";return text.trim()
  .replaceAll("(?iuU)\\bточка\\s+с\\s+запятой\\b",";")
  .replaceAll("(?iuU)\\bвопросительный\\s+знак\\b[?]?","?")
  .replaceAll("(?iuU)\\bвосклицательный\\s+знак\\b[!]?","!")
  .replaceAll("(?iuU)\\bновая\\s+строка\\b","\n")
  .replaceAll("(?iuU)\\bоткрыть\\s+скобку\\b","(")
  .replaceAll("(?iuU)\\bзакрыть\\s+скобку\\b",")")
  .replaceAll("(?iuU)(?<!слово )\\bточка\\b(?!\\s+(?:зрения|доступа|отсч[её]та|опоры|роста|кипения|плавления|на карте)\\b)[.]?",".")
  .replaceAll("(?iuU)(?<!слово )\\bзапятая\\b[,]?",",")
  .replaceAll("(?iuU)(?<!слово )\\bдвоеточие\\b[:]?",":")
  .replaceAll("(?iuU)(?<!слово )\\bтире\\b","—")
  .replaceAll("[ \\t]+([.,!?;:)])","$1").replaceAll("\\([ \\t]+","(")
  .replaceAll("[ \\t]*\\n[ \\t]*","\n").replaceAll("[ \\t]*(—)[ \\t]*"," $1 ").replaceAll("[ \\t]+"," ");}
 private static String word(String s){return s.toLowerCase(Locale.ROOT).replaceAll("[^\\p{L}\\p{N}]","");}
}
