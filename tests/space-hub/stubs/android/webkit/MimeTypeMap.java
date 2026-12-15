package android.webkit;
public class MimeTypeMap {
 public static MimeTypeMap getSingleton(){return new MimeTypeMap();}
 public String getMimeTypeFromExtension(String ext){return "pdf".equals(ext)?"application/pdf":null;}
}
