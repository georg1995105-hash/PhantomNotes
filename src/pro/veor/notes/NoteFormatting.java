package pro.veor.notes;

import java.util.*;

/** Backward-compatible formatting metadata stored in the existing mono_ranges column. */
final class NoteFormatting {
 static final String THEME="m1", NO_FILL="m0", BLUE="m2", LINK="l";
 static final String DIVIDER="────────";
 static final class Range {
  final int start,end; final String type;
  Range(int start,int end,String type){this.start=start;this.end=end;this.type=type;}
 }
 static boolean validType(String type){return THEME.equals(type)||NO_FILL.equals(type)||BLUE.equals(type)||LINK.equals(type)||type.matches("s(1[4-9]|2[0-8])")||type.matches("d[0-2]");}
 static List<Range> read(String stored,CharSequence text){
  ArrayList<Range> out=new ArrayList<>();if(stored==null||stored.isEmpty())return out;
  for(String token:stored.split(";")){try{
   String[] p=token.split(":",-1);if(p.length<2||p.length>3)continue;
   int a=Integer.parseInt(p[0]),b=Integer.parseInt(p[1]);String type=p.length==2?THEME:p[2];
   if(a<0||b<=a||b>text.length()||!validType(type))continue;
   if(type.startsWith("d")&&!DIVIDER.contentEquals(text.subSequence(a,b)))continue;
   out.add(new Range(a,b,type));
  }catch(RuntimeException ignored){}}
  return out;
 }
 static String write(List<Range> ranges,CharSequence text){
  ArrayList<Range> sorted=new ArrayList<>(ranges);sorted.sort(Comparator.comparingInt((Range r)->r.start).thenComparingInt(r->r.end).thenComparing(r->r.type));
  StringBuilder out=new StringBuilder();String last="";
  for(Range r:sorted){if(r.start<0||r.end<=r.start||r.end>text.length()||!validType(r.type))continue;
   if(r.type.startsWith("d")&&!DIVIDER.contentEquals(text.subSequence(r.start,r.end)))continue;
   String token=r.start+":"+r.end+(THEME.equals(r.type)?"":":"+r.type);if(token.equals(last))continue;
   if(out.length()>0)out.append(';');out.append(token);last=token;
  }return out.toString();
 }
 static int[] lineRange(CharSequence text,int cursor){int end=insertionAfterLine(text,cursor);int start=Math.max(0,Math.min(cursor,text.length()));while(start>0&&text.charAt(start-1)!='\n')start--;return new int[]{start,end};}
 static int insertionAfterLine(CharSequence text,int cursor){int p=Math.max(0,Math.min(text.length(),cursor));while(p<text.length()&&text.charAt(p)!='\n')p++;return p;}
}
