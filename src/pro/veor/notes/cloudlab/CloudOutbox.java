package pro.veor.notes.cloudlab;

import java.io.*;
import java.nio.file.*;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.util.*;
import javax.crypto.*;
import javax.crypto.spec.*;
import static pro.veor.notes.cloudlab.PackedFiles.*;

/** Small encrypted, authenticated outbox records. No original file is copied.
 * Retain an exact staged commit until confirmed, including an unknown PUT
 * outcome. The writer holds its exclusive quota lease during one transaction. */
public final class CloudOutbox {
    private static final String FORMAT="notes-bucket/outbox/v1/";
    private static final int NONCE=12, MAX=5*1024*1024+256;
    private static final SecureRandom rng=new SecureRandom();
    private final Path directory;
    private final SecretKeySpec key;
    private final String scope;

    public CloudOutbox(Path directory,String vault,String writer,byte[] recovery)throws IOException{
        test(vault.matches("[0-9a-f]{32}")&&writer.matches("[0-9a-f]{32}")&&recovery.length==32,"Untrusted outbox scope");
        this.directory=directory.toAbsolutePath();
        this.scope=FORMAT+vault+"/"+writer+"/";
        try{
            Mac m=Mac.getInstance("HmacSHA256");
            m.init(new SecretKeySpec(recovery,"HmacSHA256"));
            byte[] domainKey=m.doFinal(text(scope));
            try{this.key=new SecretKeySpec(domainKey,"AES");}
            finally{Arrays.fill(domainKey,(byte)0);}
        }catch(GeneralSecurityException denied){throw new IOException("Cannot protect outbox",denied);}
        Files.createDirectories(directory);
    }
    public void save(String slot,byte[] data)throws IOException {
        Path name=valid(slot);
        test(data.length<=MAX,"Outbox record is too big");
        byte[] nonce=new byte[NONCE];rng.nextBytes(nonce);byte[] encoded=wrap(slot,nonce,data,Cipher.ENCRYPT_MODE);
        Path pending=Files.createTempFile(directory,"staging-", ".tm");
        try{
            try(FileOutputStream file=new FileOutputStream(pending.toFile())){
                file.write(nonce);file.write(encoded);file.getFD().sync();
            }
            Files.move(pending,name,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
            forceDirectory();
        }finally{Files.deleteIfExists(pending);Arrays.fill(encoded,(byte)0);}
    }
    public byte[] load(String slot)throws IOException{
        Path name=valid(slot);
        if(Files.notExists(name))return null;
        long count=Files.size(name);
        test(count>=NONCE+TAG&&count<=MAX+NONCE+TAG,"Outbox record cannot be verified");
        try(InputStream in=Files.newInputStream(name)){
            byte[] nonce=new byte[NONCE],ciphertext=new byte[(int)count-NONCE];
            read(in,nonce);read(in,ciphertext);
            test(in.read()==-1,"Outbox record changed");
            try{return wrap(slot,nonce,ciphertext,Cipher.DECRYPT_MODE);}
            finally{Arrays.fill(ciphertext,(byte)0);}
        }
    }
    boolean has(String slot)throws IOException{return Files.exists(valid(slot));}
    public void remove(String slot)throws IOException {
        if(Files.deleteIfExists(valid(slot)))forceDirectory();
    }
    private static void read(InputStream input,byte[] buffer)throws IOException {
        new DataInputStream(input).readFully(buffer);
    }
    private void forceDirectory()throws IOException {
        // A crash cannot acknowledge state that only reached the directory cache.
        try(FileChannel parent=FileChannel.open(directory,StandardOpenOption.READ)){parent.force(true);}
    }
    private Path valid(String slot)throws IOException{
        test(slot!=null&&slot.matches("(?:scan|scan-work|scan-part-[0-9]{1,5}|pending|first-visible|partial|partial-attempted|cursor|(?:item|single)-[0-9a-f]{64}|(?:receipt|checked|page|replay)-[0-9]{1,5})"),"Invalid outbox slot");
        return directory.resolve(slot+".bin");
    }
    private byte[] wrap(String slot,byte[] nonce,byte[] data,int mode)throws IOException{
        try{
            Cipher gcm=Cipher.getInstance("AES/GCM/NoPadding");
            gcm.init(mode,key,new GCMParameterSpec(8*TAG,nonce));
            gcm.updateAAD((scope+slot).getBytes(StandardCharsets.US_ASCII));
            return gcm.doFinal(data);
        }catch(GeneralSecurityException denied){throw new IOException("Outbox record cannot be verified",denied);}
    }
}
