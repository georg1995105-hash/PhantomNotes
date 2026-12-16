package pro.veor.notes.cloudlab;

import java.io.*;
import java.util.*;

/** Narrow adapter around a signed, HTTPS path-style S3 client's three calls.
 * No signing, endpoint selection, account keys, redirects, deletes, bucket/ACL
 * mutations, or platform dependency is built into this research module. */
final class S3Store implements Vault.Store {
    final String bucket;
    final String namespace;
    private final Api client;

    interface Api {
        void putObject(String bucket,String key,byte[] encryptedBody)throws IOException;
        /** Caller must close the response stream. SDK must set timeouts and
         * disable retries across a changed origin. No error-body text in logs. */
        InputStream getObject(String bucket,String key)throws IOException;
        /** The wire parser/SDK must cap the body before constructing this page. */
        Page listObjectsV2(String bucket,String prefix,String continuation,int pageSize)throws IOException;
    }
    static final class Page {
        final List<String> keys;
        final boolean truncated;
        final String next;
        Page(List<String> keys,boolean truncated,String next){
            this.keys=keys;this.truncated=truncated;this.next=next;
        }
    }

    S3Store(Api client,String bucket,String vaultId) {
        this.client=Objects.requireNonNull(client);
        // Path-style bucket, allows Blomp's email-derived name syntax while
        // rejecting path characters, CRLF, percent escapes and userinfo.
        if(bucket==null||!bucket.matches("[a-zA-Z0-9][a-zA-Z0-9._-]{0,253}")||bucket.contains("..")
                ||vaultId==null||!vaultId.matches("[0-9a-f]{32}"))
            throw new IllegalArgumentException("Invalid bucket or vault ID");
        this.bucket=bucket;
        namespace="space-v1/"+vaultId+"/";
    }
    private void objectKey(String key)throws IOException {
        if(!key.startsWith(namespace)||!key.substring(namespace.length()).matches(
           "(?:blob/[0-9a-f]{64}|catalog/[0-9a-f]{64}/[0-9]{19}-[0-9a-f]{64})"))
            throw new IOException("Unexpected key outside vault format");
    }
    @Override public void put(String key,byte[] ciphertext)throws IOException {
        objectKey(key);
        if(ciphertext.length<Vault.NONCE+Vault.TAG||ciphertext.length>Vault.MANIFEST_LIMIT+128+Vault.NONCE+Vault.TAG)
            throw new IOException("Object too large or short");
        // Even stores without conditional PUT are safe for retries of the same
        // exact encrypted body: this is its cryptographic content address.
        byte[] expected;
        try {expected=java.security.MessageDigest.getInstance("SHA-256").digest(ciphertext);}
        catch(java.security.NoSuchAlgorithmException e){throw new AssertionError(e);}
        int end=key.length();
        for(int i=0;i<32;i++){
            int a=Character.digit(key.charAt(end-64+i*2),16),b=Character.digit(key.charAt(end-63+i*2),16);
            if((byte)(a*16+b)!=expected[i])throw new IOException("Ciphertext does not match object key");
        }
        client.putObject(bucket,key,ciphertext);
    }
    @Override public byte[] get(String key,int maxBytes)throws IOException {
        objectKey(key);
        if(maxBytes<=0||maxBytes>Vault.MANIFEST_LIMIT+128+Vault.NONCE+Vault.TAG)throw new IOException("Invalid GET bound");
        try(InputStream remote=client.getObject(bucket,key);
            ByteArrayOutputStream data=new ByteArrayOutputStream(Math.min(maxBytes,8192))){
            byte[] buf=new byte[Math.min(maxBytes,8192)];
            int left=maxBytes;
            while(left>0){
                int n=remote.read(buf,0,Math.min(left,buf.length));
                if(n<0)return data.toByteArray();
                if(n==0)throw new IOException("Stalled object stream");
                data.write(buf,0,n);left-=n;
            }
            if(remote.read()!=-1)throw new IOException("Object exceeds verified size bound");
            return data.toByteArray();
        }
    }
    interface StartPage {void check()throws IOException;}
    @Override public List<String> list(String prefix,int maxKeys)throws IOException {
        return list(prefix,maxKeys,()->{});
    }
    List<String> list(String prefix,int maxKeys,StartPage start)throws IOException {
        if(!prefix.startsWith(namespace)||!prefix.substring(namespace.length()).matches("catalog/[0-9a-f]{64}/")
            ||maxKeys<=0||maxKeys>Vault.HISTORY_LIMIT)throw new IOException("Unexpected LIST scope");
        Set<String> tokens=new HashSet<>(),result=new LinkedHashSet<>();
        String token=null;
        int budget=maxKeys;
        int maxPages=maxKeys+1;
        for(int pageNo=0;pageNo<maxPages;pageNo++){
            start.check();
            int requested=Math.min(budget+1,1000);
            Page page=client.listObjectsV2(bucket,prefix,token,requested);
            if(page.keys.size()>requested)throw new IOException("Too many keys in response");
            for(String key:page.keys){
                if(!key.startsWith(prefix)||key.length()>512)throw new IOException("Cross-source LIST result");
                objectKey(key);
                if(result.add(key)&&--budget<0)throw new IOException("Manifest history budget exceeded");
            }
            if(!page.truncated)return new ArrayList<>(result);
            if(page.next==null||page.next.isEmpty()||page.next.length()>4096||!tokens.add(page.next))
                throw new IOException("Malformed LIST pagination");
            token=page.next;
        }
        throw new IOException("LIST pagination budget exceeded");
    }
}
