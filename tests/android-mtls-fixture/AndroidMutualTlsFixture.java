package pro.veor.notes.prototype;

import android.app.Activity;
import android.app.Instrumentation;
import android.os.Build;
import android.os.Bundle;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.math.BigInteger;
import java.net.InetAddress;
import java.net.Socket;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.KeyStore;
import java.security.Principal;
import java.security.PublicKey;
import java.security.PrivateKey;
import java.security.cert.Certificate;
import java.security.cert.X509Certificate;
import java.security.spec.ECGenParameterSpec;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import javax.net.ssl.KeyManager;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLEngine;
import javax.net.ssl.SSLException;
import javax.net.ssl.SSLServerSocket;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.TrustManagerFactory;
import javax.net.ssl.X509ExtendedKeyManager;
import javax.security.auth.x500.X500Principal;

/** Separate disposable package; Android Keystore keys and connections are freshly generated on-device. */
public final class AndroidMutualTlsFixture extends Instrumentation {
    private static final String PACKAGE="pro.veor.notes.mtlsfixtureqa", PROVIDER="AndroidKeyStore";
    private static final int TIMEOUT=6000, MARKER=0x5a,REPLY=0x36;
    private KeyStore keyStore;
    private final List<String> testAliases=new ArrayList<>();

    @Override public void onCreate(Bundle arguments){super.onCreate(arguments);start();}
    @Override public void onStart(){
        super.onStart();
        Bundle evidence=new Bundle();
        ActivityResult result;
        try{
            need(PACKAGE.equals(getTargetContext().getPackageName()),"disposable package guard");
            need(Build.VERSION.SDK_INT>=28,"minimum API");
            keyStore=KeyStore.getInstance(PROVIDER);keyStore.load(null);
            Identity a=key(),b=key(),c=key(),newB=key();
            run(a,b,c,newB,"TLSv1.2");
            evidence.putString("tls12","pass");
            if(Build.VERSION.SDK_INT>=29){run(a,b,c,newB,"TLSv1.3");evidence.putString("tls13","pass");}
            result=new ActivityResult(Activity.RESULT_OK,null);
        }catch(Exception|AssertionError failure){
            evidence.putString("failure",failure.getClass().getSimpleName());
            if(failure instanceof AssertionError)evidence.putString("assertion",failure.getMessage());
            result=new ActivityResult(Activity.RESULT_CANCELED,null);
        }finally{
            try{
                for(String alias:testAliases){keyStore.deleteEntry(alias);need(!keyStore.containsAlias(alias),"temporary alias cleanup");}
            }catch(Exception|AssertionError failure){evidence.putString("cleanup","failed");}
        }
        boolean pass=result.getResultCode()==Activity.RESULT_OK&&!evidence.containsKey("cleanup");
        evidence.putInt("device_api",Build.VERSION.SDK_INT);
        evidence.putString("result",pass?"PASS Android platform mTLS fixture":"FAIL Android platform mTLS fixture");
        finish(pass?Activity.RESULT_OK:Activity.RESULT_CANCELED,evidence);
    }

    private static final class Identity {
        final String alias;
        final PrivateKey handle;
        final X509Certificate cert;
        Identity(String alias,PrivateKey handle,X509Certificate cert){this.alias=alias;this.handle=handle;this.cert=cert;}
    }
    private Identity key()throws Exception{
        String alias="notes.mtls.qa."+UUID.randomUUID();
        testAliases.add(alias);
        KeyPairGenerator generator=KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC,PROVIDER);
        long now=System.currentTimeMillis();
        generator.initialize(new KeyGenParameterSpec.Builder(alias,KeyProperties.PURPOSE_SIGN|KeyProperties.PURPOSE_VERIFY)
                .setAlgorithmParameterSpec(new ECGenParameterSpec("secp256r1"))
                // Conscrypt may already have hashed the transcript when it delegates an EC signature.
                .setDigests(KeyProperties.DIGEST_NONE,KeyProperties.DIGEST_SHA256,KeyProperties.DIGEST_SHA384,KeyProperties.DIGEST_SHA512)
                .setCertificateSubject(new X500Principal("CN=Disposable Notes transport test"))
                .setCertificateSerialNumber(new BigInteger(UUID.randomUUID().toString().replace("-",""),16).add(BigInteger.ONE))
                .setCertificateNotBefore(new Date(now-60_000L)).setCertificateNotAfter(new Date(now+3_600_000L))
                .build());
        KeyPair pair=generator.generateKeyPair();
        need(pair!=null&&pair.getPrivate()!=null,"generated fixture key handle unavailable");
        Certificate entry=keyStore.getCertificate(alias);
        need(entry!=null,"fixture certificate unavailable");
        need(entry instanceof X509Certificate,"fixture certificate is not X.509");
        X509Certificate cert=(X509Certificate)entry;
        requireIdenticalPublicIdentity(pair.getPublic(),cert.getPublicKey());
        cert.verify(pair.getPublic());
        return new Identity(alias,pair.getPrivate(),cert);
    }

    // Android Keystore and CertificateFactory can wrap the same public key in different
    // Java classes. Check identical standard X.509 public encoding, never private bytes.
    static void requireIdenticalPublicIdentity(PublicKey generated,PublicKey leaf){
        need(generated!=null&&leaf!=null,"fixture public key unavailable");
        need("EC".equalsIgnoreCase(generated.getAlgorithm())&&"EC".equalsIgnoreCase(leaf.getAlgorithm()),
                "fixture public-key algorithm mismatch");
        need("X.509".equalsIgnoreCase(generated.getFormat())&&"X.509".equalsIgnoreCase(leaf.getFormat()),
                "fixture public key is not X.509 encoded");
        byte[] left=generated.getEncoded(),right=leaf.getEncoded();
        need(left!=null&&right!=null&&left.length>0&&right.length>0,"fixture public-key encoding unavailable");
        need(Arrays.equals(left,right),"fixture certificate does not identify the generated public key");
    }

    // Test alias selection only; this carries a Keystore handle, never encoded private material.
    // It does not choose trust, change the handshake, or implement an algorithm.
    private static final class SingleFixtureIdentity extends X509ExtendedKeyManager {
        private final Identity id;
        SingleFixtureIdentity(Identity id){this.id=id;}
        private String select(String type){return type!=null&&(type.equals("EC")||type.startsWith("EC_"))?id.alias:null;}
        private String select(String[] types){
            if(types!=null)for(String type:types)if(select(type)!=null)return id.alias;
            return null;
        }
        private String[] aliases(String type){String alias=select(type);return alias==null?null:new String[]{alias};}
        @Override public String[] getClientAliases(String type,Principal[] issuers){return aliases(type);}
        @Override public String chooseClientAlias(String[] types,Principal[] issuers,Socket socket){return select(types);}
        @Override public String[] getServerAliases(String type,Principal[] issuers){return aliases(type);}
        @Override public String chooseServerAlias(String type,Principal[] issuers,Socket socket){return select(type);}
        @Override public String chooseEngineClientAlias(String[] types,Principal[] issuers,SSLEngine engine){return select(types);}
        @Override public String chooseEngineServerAlias(String type,Principal[] issuers,SSLEngine engine){return select(type);}
        @Override public X509Certificate[] getCertificateChain(String alias){return id.alias.equals(alias)?new X509Certificate[]{id.cert}:null;}
        @Override public PrivateKey getPrivateKey(String alias){return id.alias.equals(alias)?id.handle:null;}
    }
    private static SSLContext context(Identity own,Identity approved)throws Exception{
        KeyStore isolated=KeyStore.getInstance(KeyStore.getDefaultType());isolated.load(null,null);
        isolated.setCertificateEntry("explicitly-approved-test-peer",approved.cert);
        TrustManagerFactory trust=TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        trust.init(isolated);
        SSLContext ssl=SSLContext.getInstance("TLS");
        ssl.init(new KeyManager[]{new SingleFixtureIdentity(own)},trust.getTrustManagers(),null);
        return ssl;
    }
    private static final class Outcome {
        boolean clientRead,serverRead,clientRejected,serverRejected;
    }
    private static boolean authenticated(SSLSocket socket,Identity intended,String protocol)throws IOException{
        try{socket.startHandshake();}
        catch(SSLException refused){return false;}
        Certificate[] proof=socket.getSession().getPeerCertificates();
        need(proof.length==1&&intended.cert.equals(proof[0])&&protocol.equals(socket.getSession().getProtocol()),
                "successful handshake showed unexpected identity or protocol");
        return true;
    }
    private static Outcome handshake(SSLContext client,SSLContext server,Identity clientExpected,
            Identity serverExpected,String protocol)throws Exception{
        InetAddress loopback=InetAddress.getByAddress(new byte[]{127,0,0,1});
        ExecutorService executor=Executors.newSingleThreadExecutor();
        Outcome outcome=new Outcome();
        try(SSLServerSocket listener=(SSLServerSocket)server.getServerSocketFactory().createServerSocket(0,1,loopback)){
            listener.setSoTimeout(TIMEOUT);
            listener.setEnabledProtocols(new String[]{protocol});listener.setNeedClientAuth(true);
            Future<?> worker=executor.submit(()->{
                try(SSLSocket socket=(SSLSocket)listener.accept()){
                    socket.setSoTimeout(TIMEOUT);
                    if(!authenticated(socket,serverExpected,protocol)){outcome.serverRejected=true;return null;}
                    need(new DataInputStream(socket.getInputStream()).readUnsignedByte()==MARKER,"unexpected fixture marker");
                    outcome.serverRead=true;
                    DataOutputStream out=new DataOutputStream(socket.getOutputStream());out.writeByte(REPLY);out.flush();
                }catch(IOException closed){/* Peer may close first. Not by itself proof of a rejection. */}
                return null;
            });
            try(SSLSocket socket=(SSLSocket)client.getSocketFactory().createSocket(loopback,listener.getLocalPort())){
                socket.setSoTimeout(TIMEOUT);socket.setEnabledProtocols(new String[]{protocol});
                if(!authenticated(socket,clientExpected,protocol))outcome.clientRejected=true;
                else{
                    DataOutputStream out=new DataOutputStream(socket.getOutputStream());out.writeByte(MARKER);out.flush();
                    need(new DataInputStream(socket.getInputStream()).readUnsignedByte()==REPLY,"unexpected fixture reply");
                    outcome.clientRead=true;
                }
            }catch(IOException closed){/* Peer may close first. Not by itself proof of a rejection. */}
            worker.get(TIMEOUT+3000,TimeUnit.MILLISECONDS);
            return outcome;
        }finally{executor.shutdownNow();}
    }
    private static void passed(Outcome result){
        need(result.clientRead&&result.serverRead&&!result.clientRejected&&!result.serverRejected,"positive mutual exchange");
    }
    private static void denied(Outcome result,boolean serverChecking,String reason){
        need(!result.clientRead&&!result.serverRead&&(serverChecking?result.serverRejected:result.clientRejected),reason);
    }
    private static void run(Identity a,Identity b,Identity c,Identity newB,String protocol)throws Exception{
        SSLContext aTrustsB=context(a,b),bTrustsA=context(b,a);
        passed(handshake(bTrustsA,aTrustsB,a,b,protocol));
        denied(handshake(context(c,a),aTrustsB,a,b,protocol),true,"non-enrolled device was not rejected by server");
        denied(handshake(bTrustsA,context(c,b),a,b,protocol),false,"foreign endpoint was not rejected by client");
        SSLContext rotated=context(a,newB);
        denied(handshake(bTrustsA,rotated,a,newB,protocol),true,"removed enrollment was not rejected on reconnect");
        passed(handshake(context(newB,a),rotated,a,newB,protocol));
    }
    private static void need(boolean answer,String failure){if(!answer)throw new AssertionError(failure);}
}
