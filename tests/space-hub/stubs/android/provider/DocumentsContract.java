package android.provider;

import android.net.Uri;
import java.net.URI;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
public final class DocumentsContract {
 public static final String EXTRA_LOADING="loading",EXTRA_ERROR="error";
 public static class Document {
  public static final String COLUMN_DOCUMENT_ID="id",COLUMN_DISPLAY_NAME="name",COLUMN_MIME_TYPE="mime",
   COLUMN_SIZE="size",COLUMN_LAST_MODIFIED="date",COLUMN_FLAGS="flags",MIME_TYPE_DIR="vnd.android.document/directory";
  public static final int FLAG_VIRTUAL_DOCUMENT=512,FLAG_PARTIAL=8192;
 }
 private static String[] parts(Uri uri){return URI.create(uri.toString()).getRawPath().split("/",-1);}
 private static String encode(String id){
  try{return URLEncoder.encode(id,StandardCharsets.UTF_8.name());}catch(java.io.UnsupportedEncodingException e){throw new AssertionError(e);}
 }
 private static String decode(String id){
  try{return URLDecoder.decode(id,StandardCharsets.UTF_8.name());}catch(java.io.UnsupportedEncodingException e){throw new AssertionError(e);}
 }
 public static boolean isTreeUri(Uri uri){String[] p=parts(uri);return p.length>=3&&p[1].equals("tree")&&!p[2].isEmpty();}
 public static String getTreeDocumentId(Uri uri){if(!isTreeUri(uri))throw new IllegalArgumentException();return decode(parts(uri)[2]);}
 public static String getDocumentId(Uri uri){
  String[] p=parts(uri);for(int i=1;i+1<p.length;i++)if(p[i].equals("document"))return decode(p[i+1]);
  throw new IllegalArgumentException();
 }
 public static Uri buildTreeDocumentUri(String auth,String id){return Uri.parse("content://"+auth+"/tree/"+encode(id));}
 public static Uri buildDocumentUri(String auth,String id){return Uri.parse("content://"+auth+"/document/"+encode(id));}
 public static Uri buildDocumentUriUsingTree(Uri tree,String id){return Uri.parse(buildTreeDocumentUri(tree.getAuthority(),getTreeDocumentId(tree))+"/document/"+encode(id));}
 public static Uri buildChildDocumentsUriUsingTree(Uri tree,String id){return Uri.parse(buildDocumentUriUsingTree(tree,id)+"/children");}
}
