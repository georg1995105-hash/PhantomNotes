package pro.veor.notes;

import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import java.nio.ByteBuffer;
import java.security.*;
import javax.crypto.*;

final class NotePin {
 private static final String ALIAS="notes.pin.v1";
 private static synchronized SecretKey key(boolean create) throws Exception {
  KeyStore vault=KeyStore.getInstance("AndroidKeyStore");
  vault.load(null);
  SecretKey key=(SecretKey)vault.getKey(ALIAS,null);
  if(key!=null)return key;
  if(!create)throw new KeyStoreException();
  KeyGenerator gen=KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_HMAC_SHA256,"AndroidKeyStore");
  gen.init(new KeyGenParameterSpec.Builder(ALIAS,KeyProperties.PURPOSE_SIGN)
    .setDigests(KeyProperties.DIGEST_SHA256).build());
  return gen.generateKey();
 }
 static byte[] digest(long id,byte[] salt,String pin,boolean create)throws Exception {
  if(!pin.matches("[0-9]{4}"))throw new IllegalArgumentException();
  Mac mac=Mac.getInstance("HmacSHA256");
  mac.init(key(create));
  mac.update(ByteBuffer.allocate(8).putLong(id).array());
  mac.update(salt);
  return mac.doFinal(pin.getBytes(java.nio.charset.StandardCharsets.US_ASCII));
 }
}
