package pro.veor.notes;

import java.net.URI;

/** Conservative, offline styling for a single, explicitly pasted text item. */
final class SmartPaste {
 enum Kind { TEXT, LINK, NUMBER }
 static final class Match {
  final Kind kind;
  final int start,end;
  Match(Kind kind,int start,int end){this.kind=kind;this.start=start;this.end=end;}
 }
 static Match classify(String value){
  if(value==null||value.isEmpty())return new Match(Kind.TEXT,0,0);
  int a=0,b=value.length();
  while(a<b&&space(value.charAt(a)))a++;
  while(b>a&&space(value.charAt(b-1)))b--;
  if(a==b||b-a>8192)return new Match(Kind.TEXT,0,value.length());
  String core=value.substring(a,b);
  if(isWebLink(core))return new Match(Kind.LINK,a,b);
  if(isNumber(core))return new Match(Kind.NUMBER,a,b);
  return new Match(Kind.TEXT,0,value.length());
 }
 private static boolean space(char c){return Character.isWhitespace(c)||Character.isSpaceChar(c);}
 private static boolean isWebLink(String core){
  // Only explicit web URLs: never reinterpret arbitrary text, other URI schemes,
  // malformed addresses or credential-bearing URLs as an external action.
  if(!core.regionMatches(true,0,"https://",0,8)&&!core.regionMatches(true,0,"http://",0,7))return false;
  try{
   URI u=new URI(core);return u.getHost()!=null&&u.getUserInfo()==null&&u.getPort()<=65535;
  }catch(Exception ignored){return false;}
 }
 private static boolean isNumber(String core){
  // Treat standalone numbers/telephone strings as copyable data. Never modify
  // grouping, signs, leading zeroes or spaces, and do not guess dates/addresses.
  if(core.length()>64)return false;
  int digits=0,parens=0;
  for(int i=0;i<core.length();i++){
   char c=core.charAt(i);
   if(c>='0'&&c<='9'){digits++;continue;}
   if(c=='+'&&i==0)continue;
   if(c=='('&&parens==0){parens++;continue;}
   if(c==')'&&parens==1){parens--;continue;}
   if(c=='-'||c==' '||c=='\u00a0'||c=='\u202f')continue;
   return false;
  }
  char last=core.charAt(core.length()-1);
  return digits>=3&&digits<=32&&parens==0&&last>='0'&&last<='9';
 }
}
