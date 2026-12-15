package pro.veor.notes;

import java.nio.charset.StandardCharsets;
import java.security.*;
import java.util.*;
import javax.crypto.*;
import javax.crypto.spec.*;

final class SpaceCode {
    static final SecureRandom rng=new SecureRandom();
    static final String ABC="23456789ABCDEFGHJKLMNPQRSTUVWXYZ";
    final String text,host,room;
    private final SecretKeySpec key;

    static byte[] random(int n){
        byte[] bytes=new byte[n];rng.nextBytes(bytes);return bytes;
    }
    static String fresh(){
        StringBuilder s=new StringBuilder();
        for(int i=0;i<26;i++)s.append(ABC.charAt(rng.nextInt(32)));
        return s.toString();
    }
    static String hex(byte[] b){
        StringBuilder s=new StringBuilder();
        for(byte v:b)s.append(Character.forDigit((v&255)>>>4,16)).append(Character.forDigit(v&15,16));
        return s.toString();
    }
    static String id(){return hex(random(16));}
    static byte[] utf(String s){return s.getBytes(StandardCharsets.UTF_8);}
    static byte[] digest(String s){
        try{return MessageDigest.getInstance("SHA-256").digest(utf(s));}
        catch(GeneralSecurityException ex){throw new AssertionError(ex);}
    }
    SpaceCode(String raw){
        String[] parts=raw.trim().split("/",-1);
        host=parts.length==1?"":parts[0].toLowerCase(Locale.ROOT);
        if(parts.length>2||parts.length==2&&(!host.matches("[a-z0-9][a-z0-9.-]{1,120}\\.[a-z]{2,20}")||host.contains("..")))throw new IllegalArgumentException();
        String body=parts[parts.length-1].replaceAll("[-\\s]","").toUpperCase(Locale.ROOT);
        if(!body.matches("["+ABC+"]{26}"))throw new IllegalArgumentException();
        text=host.isEmpty()?body:host+"/"+body;
        room=hex(digest("space-relay-1:"+body));
        key=new SecretKeySpec(digest("space-key-1:"+body),"AES");
    }
    // Both session identifiers are fresh random values, independent of the persistent device ID.
    byte[] crypt(boolean encrypt,String from,String to,long sequence,byte[] data)throws GeneralSecurityException{
        Cipher c=Cipher.getInstance("AES/GCM/NoPadding");
        byte[] iv=encrypt?random(12):Arrays.copyOf(data,12);
        c.init(encrypt?Cipher.ENCRYPT_MODE:Cipher.DECRYPT_MODE,key,new GCMParameterSpec(128,iv));
        c.updateAAD(utf("notes-space-1:"+from+":"+to+":"+sequence));
        if(!encrypt)return c.doFinal(data,12,data.length-12);
        byte[] out=new byte[12+data.length+16];
        System.arraycopy(iv,0,out,0,12);
        c.doFinal(data,0,data.length,out,12);return out;
    }
    String proof(String msg){
        try{
            Mac m=Mac.getInstance("HmacSHA256");
            m.init(new SecretKeySpec(key.getEncoded(),"HmacSHA256"));
            return hex(m.doFinal(utf("lan:"+msg)));
        }catch(GeneralSecurityException ex){throw new AssertionError(ex);}
    }
}
