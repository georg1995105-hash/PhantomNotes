package pro.veor.notes.cloudlab;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/** Header-based S3 SigV4, not a presigning or generic endpoint API. */
final class S3SigV4 {
    private static final String ALGORITHM="AWS4-HMAC-SHA256";
    private static final char[] HEX="0123456789ABCDEF".toCharArray();
    private static final String EMPTY_HASH=sha256(new byte[0]);
    private static final DateTimeFormatter DATE=DateTimeFormatter.ofPattern("uuuuMMdd'T'HHmmss'Z'",Locale.ROOT)
            .withZone(ZoneOffset.UTC);
    private S3SigV4(){}

    static String encode(String raw,boolean keepSlash){
        StringBuilder out=new StringBuilder();
        for(byte b:utf8(raw)){
            int c=b&255;
            if(c>='A'&&c<='Z'||c>='a'&&c<='z'||c>='0'&&c<='9'||c=='-'||c=='_'||c=='.'||c=='~'||keepSlash&&c=='/')
                out.append((char)c);
            else out.append('%').append(HEX[c>>>4]).append(HEX[c&15]);
        }
        return out.toString();
    }
    static String query(Map<String,String> params){
        Map<String,String> encoded=new TreeMap<>();
        for(Map.Entry<String,String> e:params.entrySet())encoded.put(encode(e.getKey(),false),encode(e.getValue(),false));
        StringBuilder query=new StringBuilder();
        for(Map.Entry<String,String> e:encoded.entrySet()){
            if(query.length()>0)query.append('&');
            query.append(e.getKey()).append('=').append(e.getValue());
        }
        return query.toString();
    }
    static Map<String,String> sign(String method,String path,String query,String host,String region,String id,
                                    byte[] secret,String token,String range,byte[] payload,Instant now){
        String timestamp=DATE.format(now);
        String date=timestamp.substring(0,8);
        String hash=payload==null?EMPTY_HASH:sha256(payload);
        Map<String,String> headers=new LinkedHashMap<>();
        headers.put("host",host);
        // Bind the create-only condition to the signature. Never retry an
        // unsupported precondition as an unconditional replacement.
        if("PUT".equals(method))headers.put("if-none-match","*");
        if(range!=null)headers.put("range",range);
        headers.put("x-amz-content-sha256",hash);
        headers.put("x-amz-date",timestamp);
        if(token!=null)headers.put("x-amz-security-token",token);
        String names=String.join(";",headers.keySet());
        StringBuilder canonical=new StringBuilder(method).append('\n').append(path).append('\n').append(query).append('\n');
        for(Map.Entry<String,String> e:headers.entrySet())canonical.append(e.getKey()).append(':').append(e.getValue()).append('\n');
        canonical.append('\n').append(names).append('\n').append(hash);
        String scope=date+"/"+region+"/s3/aws4_request";
        String message=ALGORITHM+"\n"+timestamp+"\n"+scope+"\n"+sha256(utf8(canonical.toString()));
        byte[] key=new byte[secret.length+4];
        System.arraycopy(utf8("AWS4"),0,key,0,4);
        System.arraycopy(secret,0,key,4,secret.length);
        for(String part:new String[]{date,region,"s3","aws4_request"}){
            byte[] old=key;
            try{key=hmac(old,part);}finally{Arrays.fill(old,(byte)0);}
        }
        try{
            byte[] mac=hmac(key,message);
            headers.put("Authorization",ALGORITHM+" Credential="+id+"/"+scope+", SignedHeaders="+names+", Signature="+hex(mac));
            Arrays.fill(mac,(byte)0);
        }finally{Arrays.fill(key,(byte)0);}
        return headers;
    }
    static String sha256(byte[] b){
        try{return hex(MessageDigest.getInstance("SHA-256").digest(b));}
        catch(GeneralSecurityException forbidden){throw new IllegalStateException("SHA-256 unavailable");}
    }
    private static byte[] hmac(byte[] key,String data){
        try{
            Mac h=Mac.getInstance("HmacSHA256");
            h.init(new SecretKeySpec(key,"HmacSHA256"));
            return h.doFinal(utf8(data));
        }catch(GeneralSecurityException forbidden){throw new IllegalStateException("HMAC unavailable");}
    }
    private static byte[] utf8(String value){return value.getBytes(StandardCharsets.UTF_8);}
    private static String hex(byte[] b){
        StringBuilder out=new StringBuilder(b.length*2);
        for(byte x:b)out.append(HEX[(x&255)>>>4]).append(HEX[x&15]);
        return out.toString().toLowerCase(Locale.ROOT);
    }
}
