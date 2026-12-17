package com.Lilith.FMusic.dango.fanqie;

// FanqieReader (YLuzew), lib/fanqie_sign.dart: JVM implementation of the audio GET protocol.
import java.io.ByteArrayOutputStream;
import java.net.HttpURLConnection;
import java.nio.ByteBuffer;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Base64;
import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import static java.nio.ByteOrder.LITTLE_ENDIAN;
import static java.nio.charset.StandardCharsets.UTF_8;
import static java.lang.Integer.rotateLeft;

final class AudioRequest {
    private static final SecureRandom RANDOM = new SecureRandom();
    static final String DEVICE = "7" + String.format(java.util.Locale.ROOT, "%018d",
        (RANDOM.nextLong() & Long.MAX_VALUE) % 1000000000000000000L);

    static void configure(HttpURLConnection c) throws Exception {
        long time = System.currentTimeMillis()/1000;
        c.setRequestProperty("Accept","application/json");
        c.setRequestProperty("User-Agent","com.dragon.read/71332 (Linux; U; Android 15; zh_CN; sdk_gphone64_arm64; Build/AP3A.241105.008;tt-ok/3.12.13.20)");
        c.setRequestProperty("x-ss-req-ticket",String.valueOf(time*1000));
        c.setRequestProperty("x-khronos",String.valueOf(time));
        c.setRequestProperty("x-ladon",ladon(time));
        c.setRequestProperty("x-argus",argus(c.getURL().getQuery(), time));
    }

    private static byte[] pad(byte[] src) {
        int n = 16-src.length%16;
        byte[] result = Arrays.copyOf(src,src.length+n);
        Arrays.fill(result,src.length,result.length,(byte)n);
        return result;
    }

    private static String ladon(long time) throws Exception {
        byte[] nonce = new byte[4];
        RANDOM.nextBytes(nonce);
        MessageDigest md5 = MessageDigest.getInstance("MD5");
        md5.update(nonce);
        StringBuilder hex = new StringBuilder();
        for(byte b:md5.digest("1967".getBytes(UTF_8))) hex.append(String.format("%02x",b & 255));
        ByteBuffer seed = ByteBuffer.wrap(hex.toString().getBytes(UTF_8)).order(LITTLE_ENDIAN);
        long[] keys = new long[34];
        keys[0]=seed.getLong();
        long[] ring={seed.getLong(),seed.getLong(),seed.getLong()};
        for(int i=0;i<33;i++){
            ring[i%3]=(Long.rotateRight(ring[i%3],8)+keys[i])^i;
            keys[i+1]=ring[i%3]^Long.rotateLeft(keys[i],3);
        }
        ByteBuffer buf=ByteBuffer.wrap(pad((time+"-1611921764-1967").getBytes(UTF_8))).order(LITTLE_ENDIAN);
        for(int i=0;i<buf.capacity();i+=16){
            long a=buf.getLong(i), b=buf.getLong(i+8);
            for(long k:keys){
                b=k^(a+Long.rotateRight(b,8));
                a=b^Long.rotateLeft(a,3);
            }
            buf.putLong(i,a).putLong(i+8,b);
        }
        return Base64.getEncoder().encodeToString(ByteBuffer.allocate(4+buf.capacity()).put(nonce).put(buf.array()).array());
    }

    private static final class Fields extends ByteArrayOutputStream {
        void varint(long n){
            while(n>=128){write((int)n | 128);n>>>=7;}
            write((int)n);
        }
        void put(int field,long n){varint(field<<3);varint(n);}
        void put(int field,String s){put(field,s.getBytes(UTF_8));}
        void put(int field,byte[] data){varint((field<<3)|2);varint(data.length);write(data,0,data.length);}
    }

    private static String argus(String query,long time) throws Exception {
        Fields f=new Fields();
        f.put(1,1077940818); f.put(2,2); f.put(3,RANDOM.nextInt(0x7ffffffe)+1);
        f.put(4,"1967"); f.put(5,DEVICE); f.put(6,"1611921764"); f.put(7,"7.2.4.32");
        f.put(8,"v04.04.05-ov-android"); f.put(9,134744640); f.put(10,new byte[8]);
        f.put(11,0); f.put(12,time<<1); f.put(13,sm3Prefix(new byte[16])); f.put(14,sm3Prefix(query.getBytes(UTF_8)));
        Fields stats=new Fields();
        stats.put(1,1); stats.put(2,1); stats.put(3,1); stats.put(7,0xC792ECCCL);
        f.put(15,stats.toByteArray()); f.put(16,"0"); f.put(20,"none"); f.put(21,738);
        Fields model=new Fields();
        model.put(1,"NX551J"); model.put(2,8196); model.put(4,0x80E0D800L);
        f.put(23,model.toByteArray()); f.put(25,2);
        ByteBuffer blocks=ByteBuffer.wrap(pad(f.toByteArray())).order(LITTLE_ENDIAN);
        long[] k=Arrays.copyOf(new long[]{0x740c7a65a9e078fcL,0x03cf3c905915e58cL,0xd732f2cfd3510e51L,0x04531c328ae84313L},72);
        for(int i=4;i<72;i++){
            long t=Long.rotateRight(k[i-1],3)^k[i-3];
            k[i]=~k[i-4]^t^Long.rotateRight(t,1)^((0x3dc94c3a046d678bL>>>((i-4)%62))&1)^3;
        }
        for(int i=0;i<blocks.capacity();i+=16){
            long x=blocks.getLong(i), y=blocks.getLong(i+8);
            for(long key:k){
                long z=x^(Long.rotateLeft(y,1)&Long.rotateLeft(y,8))^Long.rotateLeft(y,2)^key;
                x=y; y=z;
            }
            blocks.putLong(i,x).putLong(i+8,y);
        }
        byte[] raw=ByteBuffer.allocate(blocks.capacity()+17).putLong(0xf2f7fcfff2f7fcffL)
            .put(blocks.array()).putLong(0xeafb2cfe85685191L).put((byte)0x54).array();
        ByteBuffer reversed=ByteBuffer.allocate(raw.length+2);
        for(int i=raw.length-1;i>=0;i--) reversed.put((byte)(i<8?raw[i]:raw[i]^raw[i%8]));
        reversed.putShort((short)0x616f);
        Cipher aes=Cipher.getInstance("AES/CBC/PKCS5Padding");
        aes.init(Cipher.ENCRYPT_MODE,new SecretKeySpec(pair(0xd31e3718288a1027L,0xbaab59f146a09a9cL),"AES"),
            new IvParameterSpec(pair(0xea180a0336ed352fL,0xcd24e4d50018ae54L)));
        byte[] out=aes.doFinal(reversed.array());
        return Base64.getEncoder().encodeToString(ByteBuffer.allocate(out.length+2).putShort((short)0xf281).put(out).array());
    }
    private static byte[] pair(long a,long b){return ByteBuffer.allocate(16).putLong(a).putLong(b).array();}

    // Only the first six bytes of SM3 are used in the request.
    static byte[] sm3Prefix(byte[] input){
        ByteBuffer msg=ByteBuffer.allocate((input.length+72)/64*64);
        msg.put(input).put((byte)128).putLong(msg.capacity()-8,input.length*8L);
        msg.rewind();
        int[] v={0x7380166f,0x4914b2b9,0x172442d7,0xda8a0600,0xa96f30bc,0x163138aa,0xe38dee4d,0xb0fb0e4e};
        int[] w=new int[68];
        while(msg.hasRemaining()){
            for(int i=0;i<16;i++)w[i]=msg.getInt();
            for(int i=16;i<68;i++){
                int t=w[i-16]^w[i-9]^rotateLeft(w[i-3],15);
                w[i]=t^rotateLeft(t,15)^rotateLeft(t,23)^rotateLeft(w[i-13],7)^w[i-6];
            }
            int a=v[0],b=v[1],c=v[2],d=v[3],e=v[4],f=v[5],g=v[6],h=v[7];
            for(int j=0;j<64;j++){
                int p=rotateLeft(a,12);
                int s=rotateLeft(p+e+rotateLeft(j<16?0x79cc4519:0x7a879d8a,j),7);
                int t=(j<16?a^b^c:(a&b)|(a&c)|(b&c))+d+(s^p)+(w[j]^w[j+4]);
                int u=(j<16?e^f^g:(e&f)|(~e&g))+h+s+w[j];
                d=c;c=rotateLeft(b,9);b=a;a=t;
                h=g;g=rotateLeft(f,19);f=e;e=u^rotateLeft(u,9)^rotateLeft(u,17);
            }
            v[0]^=a;v[1]^=b;v[2]^=c;v[3]^=d;v[4]^=e;v[5]^=f;v[6]^=g;v[7]^=h;
        }
        return ByteBuffer.allocate(6).putInt(v[0]).putShort((short)(v[1]>>>16)).array();
    }
}
