package pro.veor.notes.cloudlab;

import java.io.IOException;
import java.net.URI;
import java.net.URISyntaxException;
import java.util.Locale;
import okhttp3.HttpUrl;
import okhttp3.Request;

/** No caller-provided base URL, arbitrary redirect hosts or forwarded AWS credentials. */
public final class HfScope {
    public static final String REGION="us-east-1";
    private static final String DNS="[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?";
    private HfScope(){}
    public static String origin(String namespace){
        if(namespace==null||!namespace.matches(DNS))throw new IllegalArgumentException("Invalid HF namespace");
        return "https://"+namespace+".s3.hf.co/";
    }
    static boolean gateway(String authority){return authority.matches(DNS+"\\.s3\\.hf\\.co");}
    static Request download(String location,String range)throws IOException{
        if(location==null||location.length()>16384||!location.matches("[!-~]+")||location.indexOf('\\')>=0)
            throw new IOException("Invalid download redirect");
        try{
            URI uri=new URI(location);
            String host=uri.getHost();
            if(host==null||!"https".equals(uri.getScheme())||uri.getRawUserInfo()!=null||
               uri.getRawFragment()!=null||uri.getPort()!=-1||!host.equals(uri.getRawAuthority())||
               !host.toLowerCase(Locale.ROOT).matches("(?:[a-z0-9-]+\\.)*(?:xethub\\.hf\\.co|hf\\.co|huggingface\\.co)"))
                throw new IOException("Untrusted download redirect");
            HttpUrl actual=HttpUrl.parse(location);
            if(actual==null||!actual.isHttps()||!actual.host().equalsIgnoreCase(host)||
               !actual.encodedPath().equals(uri.getRawPath())||!java.util.Objects.equals(actual.encodedQuery(),uri.getRawQuery()))
                throw new IOException("Untrusted download URL");
            Request.Builder fresh=new Request.Builder().url(actual).header("Accept-Encoding","identity");
            if(range!=null)fresh.header("Range",range);
            return fresh.get().build();
        }catch(URISyntaxException|IllegalArgumentException ex){throw new IOException("Invalid download redirect");}
    }
}
