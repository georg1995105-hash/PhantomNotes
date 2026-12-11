package pro.veor.notes;

public class SmartPasteTest {
 private static void kind(String text, SmartPaste.Kind expected){
  SmartPaste.Match m=SmartPaste.classify(text);
  assert m.kind==expected:text+" -> "+m.kind;
 }
 public static void main(String[] args){
  kind("https://example.org/a?x=1&y=2#part",SmartPaste.Kind.LINK);
  kind("HTTP://example.org:8080",SmartPaste.Kind.LINK);
  kind("https://example.org:65536",SmartPaste.Kind.TEXT);
  kind("https://name:password@example.org",SmartPaste.Kind.TEXT);
  kind("javascript:alert(1)",SmartPaste.Kind.TEXT);
  kind("https://example.org\nещё текст",SmartPaste.Kind.TEXT);
  kind("https://",SmartPaste.Kind.TEXT);
  kind("Посмотри https://example.org",SmartPaste.Kind.TEXT);
  kind("+7 (900) 123-45-67",SmartPaste.Kind.NUMBER);
  kind("001234",SmartPaste.Kind.NUMBER);
  kind("1234\u00a05678\u202f9012",SmartPaste.Kind.NUMBER);
  kind("1.2.3.4",SmartPaste.Kind.TEXT);
  kind("2",SmartPaste.Kind.TEXT);
  kind("123\n456",SmartPaste.Kind.TEXT);
  kind("1234 (567",SmartPaste.Kind.TEXT);
  kind("1234 -",SmartPaste.Kind.TEXT);
  kind("обычный текст",SmartPaste.Kind.TEXT);
  kind("   ",SmartPaste.Kind.TEXT);
  String padded="  https://example.org/\n";
  SmartPaste.Match m=SmartPaste.classify(padded);
  assert m.kind==SmartPaste.Kind.LINK;
  assert "https://example.org/".equals(padded.substring(m.start,m.end));
  assert m.start==2&&m.end==padded.length()-1;
  System.out.println("Smart paste checks passed");
  checkNoteFormatting();
 }
 private static void eq(Object a,Object b){if(!java.util.Objects.equals(a,b))throw new AssertionError(a+" != "+b);}
 private static void checkNoteFormatting(){
  String text="abcdef\n"+NoteFormatting.DIVIDER+"\nxyz";
  String raw="0:3;3:6:l;0:3:m0;3:6:m2;0:6:s24;7:15:d2";
  java.util.List<NoteFormatting.Range> r=NoteFormatting.read(raw,text);eq(r.size(),6);eq(r.get(0).type,NoteFormatting.THEME);eq(r.get(1).type,NoteFormatting.LINK);
  String stable=NoteFormatting.write(r,text);eq(NoteFormatting.write(NoteFormatting.read(stable,text),text),stable);assert stable.contains("0:3;");assert stable.contains("7:15:d2");
  eq(NoteFormatting.read("-1:3;0:0;0:99;0:2:s99;0:3:d2;bad;0:3:m9;0:2:l:x",text).size(),0);
  eq(NoteFormatting.lineRange("one\ntwo",5)[0],4);eq(NoteFormatting.lineRange("one\ntwo",5)[1],7);
  eq(NoteFormatting.lineRange("one\ntwo",3)[0],0);eq(NoteFormatting.lineRange("one\ntwo",4)[0],4);
  for(int i=14;i<=28;i++)assert NoteFormatting.validType("s"+i);
  assert !NoteFormatting.validType("s13")&&!NoteFormatting.validType("s29");
  eq(NoteFormatting.insertionAfterLine("one\ntwo",1),3);eq(NoteFormatting.insertionAfterLine("one\ntwo",5),7);eq(NoteFormatting.insertionAfterLine("",0),0);
  eq(NoteFormatting.write(NoteFormatting.read("0:3;3:6:l","abcdef"),"abcdef"),"0:3;3:6:l");
  eq(NoteFormatting.read("7:15:d2","abcdef\nwrongxxx\nxyz").size(),0);
  System.out.println("NoteFormatting: backwards compatibility, colors, font size, dividers, ranges PASS");
 }
}
