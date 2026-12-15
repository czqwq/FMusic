package com.Lilith.FMusic.client.core.player.decoder.ogg;

import java.io.IOException;
import java.io.InputStream;
import java.util.function.BooleanSupplier;

import com.Lilith.FMusic.client.core.player.decoder.BuffPack;
import com.Lilith.FMusic.client.core.player.decoder.ForwardPcmDecoder;
import com.Lilith.FMusic.client.core.player.decoder.ogg.jcraft.jorbis.FancyVorbis;
import com.Lilith.FMusic.client.core.player.decoder.ogg.jcraft.jorbis.Info;

/** Decode on the playback thread. The output owns the PCM until the next read. */
public final class OggDecoder extends ForwardPcmDecoder {

    private final InputStream input;
    private final BuffPack pcm = new BuffPack();
    private FancyVorbis stream;
    private int rate;
    private int channels;

    public OggDecoder(InputStream input, BooleanSupplier active) {
        super(active);
        this.input = input;
        pcm.buff = new byte[8192];
    }

    @Override
    public boolean set() throws Exception {
        stream = new FancyVorbis(input);
        Info info = stream.getInfo(-1);
        if (info == null) return false;
        rate = info.rate;
        channels = info.channels;
        return rate > 0 && channels >= 1 && channels <= 2;
    }

    @Override
    protected BuffPack readPcm() throws IOException {
        pcm.len = stream.readPcm(pcm.buff);
        if (pcm.len == 0) return null;
        Info info = stream.getInfo(-1);
        if (pcm.len < 0 || info == null || rate != info.rate || channels != info.channels)
            throw new IOException("Damaged Vorbis stream or format change");
        return pcm;
    }

    @Override
    public void close() throws IOException {
        input.close();
    }

    @Override
    public int getOutputFrequency() {
        return rate;
    }

    @Override
    public int getOutputChannels() {
        return channels;
    }
}
