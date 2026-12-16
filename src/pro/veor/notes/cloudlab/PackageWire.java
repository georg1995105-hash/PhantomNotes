package pro.veor.notes.cloudlab;

import java.io.*;
import java.security.*;
import java.util.Arrays;

/** Same bounded encoding and P-256 envelope as the independently tested
 * package codecs. No generic Java serialization or remote inputs as keys. */
final class PackageWire {
    interface Write {void to(DataOutputStream out)throws IOException;}
    private PackageWire(){}
    static byte[] wire(Write operation)throws IOException{
        ByteArrayOutputStream body=new ByteArrayOutputStream();
        try(DataOutputStream out=new DataOutputStream(body)){operation.to(out);}
        return body.toByteArray();
    }
    static byte[] sign(byte[] raw,PrivateKey author)throws IOException{
        try{
            Signature signer=Signature.getInstance("SHA256withECDSA");
            signer.initSign(author);signer.update(raw);byte[] proof=signer.sign();
            return wire(out->{out.writeShort(proof.length);out.write(proof);out.write(raw);});
        }catch(GeneralSecurityException denied){throw new IOException("Invalid package signer");}
    }
    static byte[] verify(byte[] signed,PublicKey author)throws IOException{
        return verify(signed,author,32768);
    }
    static byte[] verify(byte[] signed,PublicKey author,int maximum)throws IOException{
        CloudPackages.require(signed!=null&&signed.length<=maximum&&author!=null);
        try(DataInputStream in=new DataInputStream(new ByteArrayInputStream(signed))){
            int n=in.readUnsignedShort();
            CloudPackages.require(n>=8&&n<=128&&n<in.available());
            byte[] signature=new byte[n],raw=new byte[in.available()-n];in.readFully(signature);in.readFully(raw);
            boolean valid=false;
            try{
                Signature verifier=Signature.getInstance("SHA256withECDSA");
                verifier.initVerify(author);verifier.update(raw);
                CloudPackages.require(verifier.verify(signature));valid=true;return raw;
            }catch(GeneralSecurityException denied){throw new IOException("Invalid package proof");}
            finally{if(!valid)Arrays.fill(raw,(byte)0);}
        }
    }
}
