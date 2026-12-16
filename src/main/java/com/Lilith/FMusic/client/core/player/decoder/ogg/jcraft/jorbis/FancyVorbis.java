package com.Lilith.FMusic.client.core.player.decoder.ogg.jcraft.jorbis;

import java.io.InputStream;

/** 直接读取浮点 PCM；旧版 read 的部分分支忽略样本偏移，不能用于连续分块输出。 */
public final class FancyVorbis extends VorbisFile {
    private int terminalError;

    public FancyVorbis(InputStream input) throws JOrbisException { super(input, null, 0); }

    public int readPcm(byte[] target) {
        if (terminalError != 0) return terminalError;
        try {
            return readPcmInternal(target);
        } catch (RuntimeException e) {
            terminalError = OV_EBADPACKET;
            throw e;
        }
    }

    private int readPcmInternal(byte[] target) {
        float[][][] channels = new float[1][][];
        int consecutiveErrors = 0;
        while (true) {
            if (decode_ready) {
                Info info = getInfo(-1);
                if (info.channels < 1 || info.channels > 2) throw new IllegalStateException("Unsupported Vorbis channels");
                int[] offsets = new int[info.channels];
                int available = vd.synthesis_pcmout(channels, offsets);
                if (available > 0) {
                    int frames = Math.min(available, target.length / (2 * info.channels));
                    if (frames == 0) throw new IllegalArgumentException("PCM buffer too small");
                    // 每个声道有独立的读取偏移；输出是逐样本交错的有符号小端 16 位。
                    int pos = 0;
                    for (int frame = 0; frame < frames; frame++) {
                        for (int channel = 0; channel < info.channels; channel++) {
                            float value = channels[0][channel][offsets[channel] + frame];
                            int sample = Math.max(-32768, Math.min(32767, Math.round(value * 32768f)));
                            target[pos++] = (byte) sample;
                            target[pos++] = (byte) (sample >> 8);
                        }
                    }
                    vd.synthesis_read(frames);
                    pcm_offset += frames;
                    consecutiveErrors = 0;
                    return pos;
                }
            }
            int result = process_packet(1);
            if (result == OV_HOLE || result == OV_EBADPACKET) {
                if (++consecutiveErrors > 64) {
                    terminalError = OV_EBADLINK;
                    return terminalError;
                }
                continue;
            }
            if (result <= 0) {
                // A damaged final packet/page followed directly by EOS is not clean EOF.
                int terminal = result == 0 && consecutiveErrors != 0 ? OV_EBADPACKET : result;
                if (terminal < 0) terminalError = terminal;
                return terminal;
            }
        }
    }
}
