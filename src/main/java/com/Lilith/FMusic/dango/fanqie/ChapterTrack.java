package com.Lilith.FMusic.dango.fanqie;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;
import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import org.concentus.OpusDecoder;

/** Single-track, non-fragmented MP4. All offsets and sample sizes are checked before decoding. */
public final class ChapterTrack {
    private final int[] offsets, sizes, starts;
    public final int channels, preSkip, samples, rate;
    private final int codec;
    private final ByteBuffer table;
    private final int entry;

    private static void check(boolean ok) {
        if (!ok) throw new IllegalArgumentException("Invalid Opus MP4");
    }

    private static int tag(String name) {
        return ByteBuffer.wrap(name.getBytes(StandardCharsets.US_ASCII)).getInt();
    }

    private static ByteBuffer box(ByteBuffer parent, int start, String type) {
        int wanted = tag(type);
        for (int p = start; p <= parent.limit() - 8;) {
            int size = parent.getInt(p);
            if (size == 0) size = parent.limit() - p;
            check(size >= 8 && size <= parent.limit() - p);
            if (parent.getInt(p + 4) == wanted) {
                ByteBuffer view = parent.duplicate();
                view.position(p + 8);
                view.limit(p + size);
                return view.slice();
            }
            p += size;
        }
        throw new IllegalArgumentException("Missing MP4 box " + type);
    }

    public static boolean matches(byte[] data) {
        if (data.length < 12 || ByteBuffer.wrap(data).getInt(4) != tag("ftyp")) return false;
        try {
            ByteBuffer stsd = box(sampleTable(ByteBuffer.wrap(data)), 0, "stsd");
            return stsd.getInt(12) == tag("Opus");
        } catch (RuntimeException invalid) { return false; }
    }

    private static ByteBuffer sampleTable(ByteBuffer file) {
        ByteBuffer node = file;
        for (String name : new String[]{"moov","trak","mdia","minf","stbl"}) node = box(node, 0, name);
        return node;
    }

    public ChapterTrack(byte[] data) {
        ByteBuffer file = ByteBuffer.wrap(data);
        ByteBuffer media = box(file, 0, "mdat");
        table = sampleTable(file);
        ByteBuffer desc = box(table, 0, "stsd");
        entry = desc.arrayOffset() + 12;
        check(desc.getInt(8) >= 36 && desc.getInt(8) <= desc.limit()-8);
        codec = desc.getInt(12) == tag("enca") ? box(box(desc,44,"sinf"),0,"frma").getInt(0) : desc.getInt(12);
        if (codec == tag("Opus")) {
            ByteBuffer config = box(desc, 44, "dOps");
            channels = config.get(1) & 255;
            preSkip = config.getShort(2) & 65535;
            rate = 48000;
            check(config.get(10) == 0 && config.getShort(8) == 0);
        } else {
            check(codec == tag("mp4a"));
            channels = desc.getShort(32);
            rate = desc.getShort(40) & 65535;
            preSkip = 0;
            check(rate >= 8000);
        }
        check(channels == 1 || channels == 2);
        ByteBuffer sz = box(table, 0, "stsz");
        int n = sz.getInt(8), uniform = sz.getInt(4);
        check(n > 0 && n <= 500000);
        offsets = new int[n];
        sizes = new int[n];
        starts = new int[n+1];
        ByteBuffer chunks = box(table, 0, "stco");
        ByteBuffer map = box(table, 0, "stsc");
        int count = chunks.getInt(4), runs = map.getInt(4);
        check(count > 0 && count <= n && runs > 0 && runs <= count && map.getInt(8) == 1);
        int index = 0, run = 0, end = media.arrayOffset();
        for (int i=1; i<=count; i++) {
            if (run+1 < runs && map.getInt(8+(run+1)*12) == i) run++;
            int num = map.getInt(12+run*12), pos = chunks.getInt(4+i*4);
            check(pos >= end && num > 0 && num <= n-index);
            for (int j=0; j<num; j++, index++) {
                int len = uniform == 0 ? sz.getInt(12+index*4) : uniform;
                check(len > 0 && len <= 65535 && pos <= media.arrayOffset()+media.limit()-len);
                offsets[index] = pos;
                sizes[index] = len;
                pos += len;
            }
            end = pos;
        }
        check(index == n);
        ByteBuffer timing = box(table, 0, "stts");
        int groups = timing.getInt(4);
        check(groups > 0 && groups <= n);
        index = 0;
        for (int i=0; i<groups; i++) {
            int num = timing.getInt(8+i*8), length = timing.getInt(12+i*8);
            check(num > 0 && num <= n-index && length > 0 && length <= 5760);
            for (int j=0; j<num; j++,index++) starts[index+1] = Math.addExact(starts[index],length);
        }
        check(index == n && starts[n] > preSkip);
        samples = starts[n] - preSkip;
    }

    public int count() { return sizes.length; }
    public int start(int i) { return starts[i]; }
    public int packetAt(int sample) {
        int i = Arrays.binarySearch(starts, sample);
        return i >= 0 ? i : Math.max(0,-i-2);
    }
    public int decode(OpusDecoder decoder, int i, short[] pcm) throws Exception {
        int frames = decoder.decode(table.array(),offsets[i],sizes[i],pcm,0,5760,false);
        check(frames >= starts[i+1]-starts[i]);
        return starts[i+1]-starts[i];
    }

    void prepare(String key, BooleanSupplier active) throws Exception {
        if (key != null) {
            ByteBuffer senc = box(table, 0, "senc");
            check(senc.getInt(0) == 0 && senc.getInt(4) == count());
            int stride = (senc.limit()-8)/count();
            check((stride == 8 || stride == 16) && senc.limit() == 8+stride*count());
            byte[] raw = new byte[16], iv = new byte[16];
            for (int i=0;i<16;i++) raw[i]=(byte)Integer.parseInt(key.substring(i*2,i*2+2),16);
            SecretKeySpec secret = new SecretKeySpec(raw,"AES");
            Cipher cipher = Cipher.getInstance("AES/CTR/NoPadding");
            byte[] data = table.array();
            senc.position(8);
            for (int i=0;i<count();i++) {
                if ((i&255)==0 && !active.getAsBoolean()) throw new CancellationException();
                senc.get(iv,0,stride);
                cipher.init(Cipher.DECRYPT_MODE,secret,new IvParameterSpec(iv));
                cipher.doFinal(data,offsets[i],sizes[i],data,offsets[i]);
            }
            ByteBuffer.wrap(data).putInt(entry,codec);
        }
        if (codec == tag("Opus")) decode(new OpusDecoder(48000,channels),0,new short[5760*channels]);
    }
}
