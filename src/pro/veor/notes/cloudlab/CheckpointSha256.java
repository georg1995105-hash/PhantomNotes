package pro.veor.notes.cloudlab;

import java.io.*;
import java.util.Arrays;

/** SHA-256 compression per FIPS 180-4, used exclusively for resumable hashing.
 * Checkpoints taken only at full 64-byte boundaries, then sealed by CloudOutbox.
 * JCA remains the implementation for encryption, signatures and one-pass hashes. */
final class CheckpointSha256 {
    private static final int[] K={
        0x428a2f98,0x71374491,0xb5c0fbcf,0xe9b5dba5,0x3956c25b,0x59f111f1,0x923f82a4,0xab1c5ed5,
        0xd807aa98,0x12835b01,0x243185be,0x550c7dc3,0x72be5d74,0x80deb1fe,0x9bdc06a7,0xc19bf174,
        0xe49b69c1,0xefbe4786,0x0fc19dc6,0x240ca1cc,0x2de92c6f,0x4a7484aa,0x5cb0a9dc,0x76f988da,
        0x983e5152,0xa831c66d,0xb00327c8,0xbf597fc7,0xc6e00bf3,0xd5a79147,0x06ca6351,0x14292967,
        0x27b70a85,0x2e1b2138,0x4d2c6dfc,0x53380d13,0x650a7354,0x766a0abb,0x81c2c92e,0x92722c85,
        0xa2bfe8a1,0xa81a664b,0xc24b8b70,0xc76c51a3,0xd192e819,0xd6990624,0xf40e3585,0x106aa070,
        0x19a4c116,0x1e376c08,0x2748774c,0x34b0bcb5,0x391c0cb3,0x4ed8aa4a,0x5b9cca4f,0x682e6ff3,
        0x748f82ee,0x78a5636f,0x84c87814,0x8cc70208,0x90befffa,0xa4506ceb,0xbef9a3f7,0xc67178f2
    };
    private final int[] h={0x6a09e667,0xbb67ae85,0x3c6ef372,0xa54ff53a,0x510e527f,0x9b05688c,0x1f83d9ab,0x5be0cd19};
    private final int[] w=new int[64];
    private final byte[] tail=new byte[64];
    private int used;
    private long size;
    void update(byte[] bytes){
        size=Math.addExact(size,bytes.length);
        int from=0;
        if(used!=0){
            int n=Math.min(64-used,bytes.length);System.arraycopy(bytes,0,tail,used,n);used+=n;from+=n;
            if(used==64){block(tail,0);Arrays.fill(tail,(byte)0);used=0;}
        }
        while(bytes.length-from>=64){block(bytes,from);from+=64;}
        if(from<bytes.length){used=bytes.length-from;System.arraycopy(bytes,from,tail,0,used);}
    }
    void save(DataOutputStream out)throws IOException{
        if(used!=0)throw new IOException("Cannot checkpoint partial hash block");
        out.writeLong(size);for(int value:h)out.writeInt(value);
    }
    static CheckpointSha256 load(DataInputStream in,long expected)throws IOException{
        CheckpointSha256 state=new CheckpointSha256();state.size=in.readLong();
        if(state.size!=expected||(state.size&63)!=0||state.size<0)throw new IOException("Invalid hash checkpoint");
        for(int i=0;i<state.h.length;i++)state.h[i]=in.readInt();
        return state;
    }
    byte[] finish(){
        tail[used++]=(byte)0x80;
        if(used>56){Arrays.fill(tail,used,64,(byte)0);block(tail,0);used=0;}
        Arrays.fill(tail,used,56,(byte)0);
        long bits=size<<3;
        for(int i=63;i>=56;i--){tail[i]=(byte)bits;bits>>>=8;}
        block(tail,0);Arrays.fill(tail,(byte)0);Arrays.fill(w,0);
        byte[] digest=new byte[32];
        for(int i=0;i<8;i++){int v=h[i];for(int j=0;j<4;j++)digest[i*4+j]=(byte)(v>>>(24-j*8));}
        Arrays.fill(h,0);size=0;used=0;
        return digest;
    }
    private void block(byte[] data,int at){
        for(int i=0;i<16;i++){
            int p=at+4*i;
            w[i]=(data[p]&255)<<24|(data[p+1]&255)<<16|(data[p+2]&255)<<8|(data[p+3]&255);
        }
        for(int i=16;i<64;i++){
            int x=w[i-15],y=w[i-2];
            w[i]=w[i-16]+(ror(x,7)^ror(x,18)^(x>>>3))+w[i-7]+(ror(y,17)^ror(y,19)^(y>>>10));
        }
        int a=h[0],b=h[1],c=h[2],d=h[3],e=h[4],f=h[5],g=h[6],p=h[7];
        for(int i=0;i<64;i++){
            int x=p+(ror(e,6)^ror(e,11)^ror(e,25))+((e&f)^(~e&g))+K[i]+w[i];
            int y=(ror(a,2)^ror(a,13)^ror(a,22))+((a&b)^(a&c)^(b&c));
            p=g;g=f;f=e;e=d+x;d=c;c=b;b=a;a=x+y;
        }
        h[0]+=a;h[1]+=b;h[2]+=c;h[3]+=d;h[4]+=e;h[5]+=f;h[6]+=g;h[7]+=p;
    }
    private static int ror(int n,int bits){return Integer.rotateRight(n,bits);}
}
