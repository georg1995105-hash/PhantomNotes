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
 }
}
