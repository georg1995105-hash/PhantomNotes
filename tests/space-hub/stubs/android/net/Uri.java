package android.net;

import android.os.Parcel;
import android.os.Parcelable;
import java.net.URI;
import java.net.URISyntaxException;

/** URI values used by the local source and catalogue checks on the host JVM. */
public final class Uri implements Parcelable {
 private final URI value;
 private Uri(URI value){this.value=value;}
 public static Uri parse(String value){return new Uri(URI.create(value));}
 public static Uri fromParts(String scheme,String part,String fragment){
  try{return new Uri(new URI(scheme,part,fragment));}
  catch(URISyntaxException e){throw new IllegalArgumentException(e);}
 }
 public String getScheme(){return value.getScheme();}
 public String getAuthority(){return value.getAuthority();}
 public String getSchemeSpecificPart(){return value.getSchemeSpecificPart();}
 public String toString(){return value.toString();}
 public boolean equals(Object other){return other instanceof Uri&&value.equals(((Uri)other).value);}
 public int hashCode(){return value.hashCode();}
 public int describeContents(){return 0;}
 public void writeToParcel(Parcel dest,int flags){throw new UnsupportedOperationException();}
 public static final class Builder {
  private String scheme,authority,path;
  public Builder scheme(String name){scheme=name;return this;}
  public Builder authority(String name){authority=name;return this;}
  public Builder appendPath(String part){path=part;return this;}
  public Uri build(){return parse(scheme+"://"+authority+"/"+path);}
 }
}
