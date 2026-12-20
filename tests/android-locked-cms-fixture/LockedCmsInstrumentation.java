package pro.veor.notes.cmslockedfixtureqa;

import android.app.Activity;
import android.app.Instrumentation;
import android.app.KeyguardManager;
import android.content.Context;
import android.content.Intent;
import android.hardware.biometrics.BiometricManager;
import android.hardware.biometrics.BiometricPrompt;
import android.os.Build;
import android.os.Bundle;
import android.os.CancellationSignal;
import android.os.PowerManager;
import android.os.SystemClock;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyInfo;
import android.security.keystore.KeyProperties;
import android.security.keystore.UserNotAuthenticatedException;
import android.util.AtomicFile;
import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.security.PrivateKey;
import java.security.Provider;
import java.security.PublicKey;
import java.util.Arrays;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import javax.crypto.Cipher;
import javax.crypto.spec.OAEPParameterSpec;
import javax.crypto.spec.PSource;
import java.security.spec.MGF1ParameterSpec;
import org.bouncycastle.asn1.DERNull;
import org.bouncycastle.asn1.cms.AuthEnvelopedData;
import org.bouncycastle.asn1.cms.KeyTransRecipientInfo;
import org.bouncycastle.asn1.cms.RecipientInfo;
import org.bouncycastle.asn1.nist.NISTObjectIdentifiers;
import org.bouncycastle.asn1.pkcs.PKCSObjectIdentifiers;
import org.bouncycastle.asn1.pkcs.RSAESOAEPparams;
import org.bouncycastle.asn1.x509.AlgorithmIdentifier;
import org.bouncycastle.cms.CMSAlgorithm;
import org.bouncycastle.cms.CMSAuthEnvelopedData;
import org.bouncycastle.cms.CMSAuthEnvelopedDataGenerator;
import org.bouncycastle.cms.CMSProcessableByteArray;
import org.bouncycastle.cms.KeyTransRecipientId;
import org.bouncycastle.cms.RecipientInformation;
import org.bouncycastle.cms.jcajce.JceCMSContentEncryptorBuilder;
import org.bouncycastle.cms.jcajce.JceKeyTransAuthEnvelopedRecipient;
import org.bouncycastle.cms.jcajce.JceKeyTransRecipientInfoGenerator;
import org.bouncycastle.jce.provider.BouncyCastleProvider;
import org.bouncycastle.operator.OutputAEADEncryptor;

/** Standards-only isolated Android primitive fixture. Not a product receiver, no network/real Notes/PIN. */
public final class LockedCmsInstrumentation extends Instrumentation {
    private static final int CREDENTIAL_WINDOW_SECONDS = 12;
    private static final int BOUND = 8 * 1024;
    private static final String OWNER = "fixture-authorized-owner";
    private static final String FOREIGN = "fixture-other-owner";
    private static final int REV = 17;
    private static final byte[] MESSAGE = ("fixture-authorized-owner\n17\n"
            + "Synthetic PhantomNotes guarded content.").getBytes(StandardCharsets.UTF_8);
    private static final Provider CMS_PROVIDER = new BouncyCastleProvider();
    private static final AlgorithmIdentifier OAEP = new AlgorithmIdentifier(PKCSObjectIdentifiers.id_RSAES_OAEP,
            new RSAESOAEPparams(new AlgorithmIdentifier(NISTObjectIdentifiers.id_sha256, DERNull.INSTANCE),
                    RSAESOAEPparams.DEFAULT_MASK_GEN_FUNCTION, RSAESOAEPparams.DEFAULT_P_SOURCE_ALGORITHM));
    private static final OAEPParameterSpec ANDROID_OAEP = new OAEPParameterSpec("SHA-256", "MGF1",
            MGF1ParameterSpec.SHA1, PSource.PSpecified.DEFAULT);

    @Override public void onCreate(Bundle args) {
        super.onCreate(args);
        start();
    }

    @Override public void onStart() {
        Context c = getTargetContext();
        KeyStore ks = null;
        String alias = "qa.cms." + UUID.randomUUID();
        Inbox box = null;
        FixtureActivity ui = null;
        CancellationSignal cancel = new CancellationSignal();
        PowerManager.WakeLock receiptCpu = null;
        int result = Activity.RESULT_CANCELED;
        Bundle finalStatus = new Bundle();
        try {
            need(Build.VERSION.SDK_INT >= 30, "API 28–29 require a separately qualified legacy credential path");
            KeyguardManager keyguard = c.getSystemService(KeyguardManager.class);
            PowerManager power = c.getSystemService(PowerManager.class);
            need(keyguard != null && power != null && keyguard.isDeviceSecure(), "Requires a secure fixture device");
            need(!keyguard.isDeviceLocked() && power.isInteractive(), "Must start after initial device unlock");
            ks = KeyStore.getInstance("AndroidKeyStore");
            ks.load(null);

            KeyPair pair = rsa(alias);
            PrivateKey privateHandle = (PrivateKey) ks.getKey(alias, null);
            need(privateHandle != null, "AndroidKeyStore private handle required");
            KeyInfo info = KeyFactory.getInstance("RSA", "AndroidKeyStore").getKeySpec(privateHandle, KeyInfo.class);
            need(info.getOrigin() == KeyProperties.ORIGIN_GENERATED
                    && info.getPurposes() == KeyProperties.PURPOSE_DECRYPT
                    && info.isUserAuthenticationRequired(), "unexpected key authorization policy");
            final boolean hw = info.isInsideSecureHardware() && info.isUserAuthenticationRequirementEnforcedBySecureHardware();
            report("KEY_POLICY:AndroidKeyStore generated/decrypt-only/credential-bound; hardwareAuth="+hw);
            byte[] kid = MessageDigest.getInstance("SHA-256").digest(pair.getPublic().getEncoded());
            byte[] sealed = seal(pair.getPublic(), kid, MESSAGE);
            byte[] wrongInnerOwner = seal(pair.getPublic(), kid, (FOREIGN+"\n"+REV+"\nfixture").getBytes(StandardCharsets.UTF_8));
            byte[] wrongInnerRevision = seal(pair.getPublic(), kid, (OWNER+"\n"+(REV-1)+"\nfixture").getBytes(StandardCharsets.UTF_8));
            box = new Inbox(new File(c.getNoBackupFilesDir(), alias + ".cms"));
            final Inbox active = box;
            expectPolicyDenial(() -> active.accept(FOREIGN, REV, sealed), "wrong owner on receipt");
            expectPolicyDenial(() -> active.accept(OWNER, REV - 1, sealed), "wrong revision on receipt");
            need(!active.file.getBaseFile().exists(), "a negative receipt created a file");

            // Fixture CPU only: this lock cannot wake the display, unlock keyguard or change the KeyMint timer.
            receiptCpu = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "NotesCMSQA:locked-receipt");
            receiptCpu.acquire(65_000);
            report("READY_FOR_LOCK");
            waitFor(() -> keyguard.isDeviceLocked() && !power.isInteractive(), 35_000, "device never reached locked + noninteractive");
            // Timed hardware proof must be expired even on API30–34 where unlocked-device-only is not used.
            long expiry = SystemClock.elapsedRealtime() + (CREDENTIAL_WINDOW_SECONDS + 1L) * 1000;
            while (SystemClock.elapsedRealtime() < expiry) {
                need(keyguard.isDeviceLocked() && !power.isInteractive(), "unexpected wake/auth before locked receipt");
                SystemClock.sleep(120);
            }
            expectNativeAuthDenied(privateHandle, sealed);
            need(keyguard.isDeviceLocked() && !power.isInteractive(), "expected actual lock before storing");
            active.accept(OWNER, REV, sealed);
            byte[] bytes = active.file.readFully();
            need(Arrays.equals(bytes, sealed) && !contains(bytes, MESSAGE)
                    && keyguard.isDeviceLocked() && !power.isInteractive(), "locked payout is not ciphertext-only");
            expectPolicyDenial(() -> active.open(OWNER, REV, null, privateHandle, kid), "open without native callback grant");
            report("LOCKED_RECEIPT:ciphertext_only;native_auth_denied;actual_keyguard_locked");
            if (receiptCpu.isHeld()) receiptCpu.release();

            waitFor(() -> !keyguard.isDeviceLocked() && power.isInteractive(), 65_000, "the current QA device was not unlocked for the fixture UI");
            ui = (FixtureActivity) startActivitySync(new Intent(c, FixtureActivity.class)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            AtomicReference<Grant> granted = new AtomicReference<>();
            AtomicReference<String> authError = new AtomicReference<>();
            CountDownLatch replied = new CountDownLatch(1);
            final FixtureActivity current = ui;
            runOnMainSync(() -> current.ready(() -> new BiometricPrompt.Builder(current)
                    .setTitle("Notes QA: authorize opening")
                    .setAllowedAuthenticators(BiometricManager.Authenticators.DEVICE_CREDENTIAL)
                    .build().authenticate(cancel, current.getMainExecutor(), new BiometricPrompt.AuthenticationCallback() {
                        @Override public void onAuthenticationSucceeded(BiometricPrompt.AuthenticationResult a) {
                            if (a.getAuthenticationType() == BiometricPrompt.AUTHENTICATION_RESULT_TYPE_DEVICE_CREDENTIAL)
                                granted.compareAndSet(null, new Grant(current));
                            else authError.set("unexpected system authenticator");
                            replied.countDown();
                        }
                        @Override public void onAuthenticationError(int code, CharSequence unused) {
                            authError.set("system auth did not succeed (" + code + ")");
                            replied.countDown();
                        }
                    })));
            report("READY_OPEN_BUTTON:hardware_auth="+hw);
            need(replied.await(70, TimeUnit.SECONDS) && authError.get() == null && granted.get() != null,
                    "genuine BiometricPrompt did not authorize: "+authError.get());
            Grant g = granted.get();
            waitFor(() -> g.live(false), 3_000, "source fixture UI not focused after system auth");
            expectPolicyDenial(() -> active.open(FOREIGN, REV, g, privateHandle, kid), "wrong owner on open");
            expectPolicyDenial(() -> active.open(OWNER, REV - 1, g, privateHandle, kid), "wrong revision on open");
            // Direct standard JCA step and whole library decrypt with the same opaque AndroidKeyStore handle.
            byte[] recovered = active.open(OWNER, REV, g, privateHandle, kid);
            try {
                need(Arrays.equals(recovered, MESSAGE), "opened bytes mismatch");
            } finally { Arrays.fill(recovered, (byte)0); }
            expectInnerDenial(wrongInnerOwner,g,privateHandle,kid);
            expectInnerDenial(wrongInnerRevision,g,privateHandle,kid);
            runOnMainSync(ui::opened);
            active.revoke();
            need(!active.file.getBaseFile().exists(), "revocation did not delete staged receiver file");
            expectPolicyDenial(() -> active.open(OWNER, REV, g, privateHandle, kid), "locally revoked copy still opened");
            expectPolicyDenial(() -> active.accept(OWNER, REV, sealed), "retired scope was resurrected");
            report("PASS:wrong_owner;wrong_revision;bad_inner_owner;bad_inner_revision;missing_auth;revoked;native_opaque_CMS_open");
            finalStatus.putString("result","PASS: device-locked ciphertext receipt and OS-authenticated exact CMS open; hardwareAuth="+hw);
            result = Activity.RESULT_OK;
        } catch (Exception e) {
            finalStatus.putString("result", "FAIL:"+e.getClass().getSimpleName()+": "+e.getMessage());
        } finally {
            cancel.cancel();
            if (receiptCpu != null && receiptCpu.isHeld()) receiptCpu.release();
            if (box != null) box.revoke();
            if (ui != null) {
                final FixtureActivity close = ui;
                runOnMainSync(close::finish);
            }
            if (ks != null) {
                try { ks.deleteEntry(alias); }
                catch (Exception cleanup) {
                    result = Activity.RESULT_CANCELED;
                    finalStatus.putString("result","FAIL: private fixture alias cleanup failed");
                }
            }
        }
        finish(result, finalStatus);
    }

    private static KeyPair rsa(String alias) throws Exception {
        KeyPairGenerator gen = KeyPairGenerator.getInstance("RSA", "AndroidKeyStore");
        KeyGenParameterSpec.Builder b = new KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_DECRYPT)
                .setKeySize(2048).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_RSA_OAEP)
                .setDigests(KeyProperties.DIGEST_SHA256).setUserAuthenticationRequired(true)
                .setUserAuthenticationParameters(CREDENTIAL_WINDOW_SECONDS, KeyProperties.AUTH_DEVICE_CREDENTIAL);
        if (Build.VERSION.SDK_INT >= 35) b.setMgf1Digests(KeyProperties.DIGEST_SHA1);
        gen.initialize(b.build());
        return gen.generateKeyPair();
    }

    private static Cipher nativeCipher(PrivateKey key) throws Exception {
        Cipher nativeDecrypt = Cipher.getInstance("RSA/ECB/OAEPPadding");
        nativeDecrypt.init(Cipher.DECRYPT_MODE, key, ANDROID_OAEP);
        return nativeDecrypt;
    }
    private static void expectNativeAuthDenied(PrivateKey key, byte[] sealed) throws Exception {
        byte[] wrapped = wrappedKey(sealed);
        try {
            byte[] unexpected = nativeCipher(key).doFinal(wrapped);
            Arrays.fill(unexpected, (byte)0);
        } catch (GeneralSecurityException denied) {
            for (Throwable t = denied; t != null; t = t.getCause())
                if (t instanceof UserNotAuthenticatedException) return;
            throw new GeneralSecurityException("native provider did not give a credential-denial result", denied);
        }
        throw new GeneralSecurityException("native RSA operation accepted while locked after credential expiry");
    }
    private static byte[] wrappedKey(byte[] sealed) throws Exception {
        AuthEnvelopedData packet = AuthEnvelopedData.getInstance(new CMSAuthEnvelopedData(sealed)
                .toASN1Structure().getContent());
        need(packet.getRecipientInfos().size() == 1, "wrong fixture recipient count");
        RecipientInfo recipient = RecipientInfo.getInstance(packet.getRecipientInfos().getObjectAt(0));
        need(!recipient.isTagged(), "exact fixture requires one RSA CMS recipient");
        KeyTransRecipientInfo info = KeyTransRecipientInfo.getInstance(recipient.getInfo());
        return info.getEncryptedKey().getOctets();
    }
    private static byte[] seal(PublicKey publicKey, byte[] kid, byte[] fixtureMessage) throws Exception {
        CMSAuthEnvelopedDataGenerator gen = new CMSAuthEnvelopedDataGenerator();
        gen.addRecipientInfoGenerator(new JceKeyTransRecipientInfoGenerator(kid, OAEP, publicKey).setProvider(CMS_PROVIDER));
        return gen.generate(new CMSProcessableByteArray(fixtureMessage), (OutputAEADEncryptor)
                new JceCMSContentEncryptorBuilder(CMSAlgorithm.AES256_GCM).setProvider(CMS_PROVIDER).build()).getEncoded();
    }

    private static final class Grant {
        final FixtureActivity activity;
        final long expiry = SystemClock.elapsedRealtime() + 6_000;
        final AtomicBoolean spent = new AtomicBoolean();
        Grant(FixtureActivity target) { activity = target; }
        boolean live(boolean spend) {
            KeyguardManager k = activity.getSystemService(KeyguardManager.class);
            boolean valid = k != null && !k.isDeviceLocked() && activity.hasWindowFocus()
                    && !activity.isFinishing() && SystemClock.elapsedRealtime() <= expiry;
            return valid && (!spend || spent.compareAndSet(false,true));
        }
    }

    private static final class Inbox {
        final AtomicFile file;
        private boolean retired;
        Inbox(File destination) { file = new AtomicFile(destination); }
        synchronized void accept(String owner, int rev, byte[] packet) throws Exception {
            exact(owner, rev);
            if (packet.length <= 0 || packet.length > BOUND) throw new PolicyDenial("length");
            FileOutputStream handle = null;
            try {
                handle = file.startWrite();
                handle.write(packet);
                file.finishWrite(handle);
            } catch (Exception failed) {
                if (handle != null) file.failWrite(handle);
                throw failed;
            }
        }
        synchronized byte[] open(String owner, int rev, Grant grant, PrivateKey key, byte[] kid) throws Exception {
            exact(owner, rev);
            if (grant == null || !grant.live(true)) throw new PolicyDenial("no live exact native UI grant");
            need(file.getBaseFile().exists() && file.getBaseFile().length() <= BOUND, "unbounded or missing local sealed file");
            return openInsideSameScope(file.readFully(), owner, rev, grant, key, kid);
        }
        synchronized void revoke() { retired = true; file.delete(); }
        private void exact(String owner, int rev) throws PolicyDenial {
            if (retired || !OWNER.equals(owner) || rev != REV) throw new PolicyDenial("owner/revision/retired");
        }
    }

    /** Shared exact decode/policy; test-only negative vectors run within the same already-authorized QA read. */
    private static byte[] openInsideSameScope(byte[] bytes,String owner,int rev,Grant grant,PrivateKey key,byte[] kid) throws Exception {
        need(grant.live(false) && bytes.length <= BOUND, "no live view or envelope exceeds bound");
        RecipientInformation incoming = new CMSAuthEnvelopedData(bytes).getRecipientInfos()
                .get(new KeyTransRecipientId(kid));
        need(incoming != null && OAEP.equals(incoming.getKeyEncryptionAlgorithm()), "nonmatching envelope metadata");
        byte[] opened = incoming.getContent(new JceKeyTransAuthEnvelopedRecipient(key)
                .setAlgorithmMapping(PKCSObjectIdentifiers.id_RSAES_OAEP, "RSA/ECB/OAEPPadding")
                .setContentProvider(CMS_PROVIDER));
        byte[] match = (owner+"\n"+rev+"\n").getBytes(StandardCharsets.UTF_8);
        if (!grant.live(false)) {
            Arrays.fill(opened,(byte)0);
            throw new GeneralSecurityException("no foreground after decrypt");
        }
        if (opened.length < match.length || !containsPrefix(opened, match)) {
            Arrays.fill(opened,(byte)0);
            throw new PolicyDenial("exact inner scope mismatch");
        }
        return opened;
    }
    private static void expectInnerDenial(byte[] negative,Grant grant,PrivateKey key,byte[] kid) throws Exception {
        try {
            byte[] unexpected = openInsideSameScope(negative, OWNER, REV, grant, key, kid);
            Arrays.fill(unexpected,(byte)0);
        } catch (PolicyDenial expected) {
            need("exact inner scope mismatch".equals(expected.getMessage()), "unexpected negative proof");
            return;
        }
        throw new GeneralSecurityException("valid CMS with wrong inner scope opened");
    }

    interface Check { void run() throws Exception; }
    interface Current { boolean now(); }
    private static final class PolicyDenial extends GeneralSecurityException {
        private static final long serialVersionUID = 1L;
        PolicyDenial(String reason) { super(reason); }
    }
    private static void expectPolicyDenial(Check test, String step) throws Exception {
        try { test.run(); }
        catch (PolicyDenial expected) { return; }
        throw new GeneralSecurityException("policy did not deny: " + step);
    }
    private static void waitFor(Current c, long timeoutMs, String error) throws Exception {
        long go = SystemClock.elapsedRealtime() + timeoutMs;
        while (!c.now() && SystemClock.elapsedRealtime() < go) SystemClock.sleep(100);
        need(c.now(), error);
    }
    private static void need(boolean pass, String reason) throws GeneralSecurityException {
        if (!pass) throw new GeneralSecurityException(reason);
    }
    private static boolean containsPrefix(byte[] v, byte[] prefix) {
        for (int i=0;i<prefix.length;i++) if (v[i]!=prefix[i]) return false;
        return true;
    }
    private static boolean contains(byte[] v, byte[] pattern) {
        for (int i=0;i+pattern.length<=v.length;i++) {
            int n=0;
            while(n<pattern.length && v[i+n]==pattern[n]) n++;
            if(n==pattern.length) return true;
        }
        return false;
    }
    private void report(String s) {
        Bundle b = new Bundle();
        b.putString("checkpoint",s);
        sendStatus(2,b);
    }
}
