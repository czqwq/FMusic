package com.Lilith.FMusic.client.core.player.decoder.m4a;

import java.io.IOException;

import com.Lilith.FMusic.client.core.player.decoder.BuffPack;
import com.Lilith.FMusic.client.core.player.decoder.m4a.aac.Decoder;
import com.Lilith.FMusic.client.core.player.decoder.m4a.aac.SampleBuffer;

/** Decode a track to interleaved, signed 16-bit little-endian PCM. */
final class AacPcmDecoder {

    private final byte[] config;
    private final SampleBuffer sample = new SampleBuffer();
    private Decoder decoder;
    int rate;
    int channels;

    AacPcmDecoder(byte[] config) throws IOException {
        this.config = config;
        decoder = new Decoder(config);
        sample.setBigEndian(false);
    }

    BuffPack decode(byte[] encoded) throws IOException {
        decoder.decodeFrame(encoded, sample);
        int frequency = sample.getSampleRate();
        int count = sample.getChannels();
        byte[] data = sample.getData();
        if (frequency <= 0 || count < 1
            || count > 2
            || sample.getBitsPerSample() != 16
            || data.length == 0
            || data.length % (count * 2) != 0) {
            throw new IOException("Invalid or unsupported AAC PCM output");
        }
        if (rate != 0 && (rate != frequency || channels != count)) {
            throw new IOException("AAC PCM format changed during playback");
        }
        rate = frequency;
        channels = count;
        BuffPack pcm = new BuffPack();
        pcm.buff = data;
        pcm.len = data.length;
        return pcm;
    }

    void reset() {
        try {
            decoder = new Decoder(config);
        } catch (IOException e) {
            throw new IllegalStateException("Could not reset AAC decoder", e);
        }
    }
}
