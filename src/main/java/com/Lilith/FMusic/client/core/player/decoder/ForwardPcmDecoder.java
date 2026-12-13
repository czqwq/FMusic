package com.Lilith.FMusic.client.core.player.decoder;

import java.io.EOFException;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.util.function.BooleanSupplier;

/** Sample-accurate positioning on a sequential stream. Backwards POS reopens the stream. */
public abstract class ForwardPcmDecoder implements IDecoder {

    private final BooleanSupplier active;
    private long position;
    private BuffPack pending;

    protected ForwardPcmDecoder(BooleanSupplier active) {
        this.active = active;
    }

    protected abstract BuffPack readPcm() throws Exception;

    @Override
    public final BuffPack decodeFrame() throws Exception {
        BuffPack block = pending != null ? pending : readChecked();
        pending = null;
        if (block != null) position += block.len / (2 * getOutputChannels());
        return block;
    }

    @Override
    public final void set(int time) throws IOException {
        long target = (long) Math.max(0, time) * getOutputFrequency() / 1000L;
        if (target < position) throw new IOException("Reopen the audio stream to seek backwards");
        int stride = getOutputChannels() * 2;
        while (position < target) {
            if (!active.getAsBoolean()) throw new InterruptedIOException("Audio positioning cancelled");
            if (pending == null) {
                try {
                    pending = readChecked();
                } catch (IOException e) {
                    throw e;
                } catch (Exception e) {
                    throw new IOException("Audio positioning failed", e);
                }
                if (pending == null) throw new EOFException("Audio ended before the requested position");
            }
            int skip = (int) Math.min(target - position, pending.len / stride);
            position += skip;
            int bytes = skip * stride;
            pending.len -= bytes;
            if (pending.len == 0) pending = null;
            else System.arraycopy(pending.buff, bytes, pending.buff, 0, pending.len);
        }
    }

    private BuffPack readChecked() throws Exception {
        BuffPack block = readPcm();
        if (block != null && (block.buff == null || block.len < 0
            || block.len > block.buff.length
            || block.len % (2 * getOutputChannels()) != 0)) throw new IOException("Invalid decoded PCM block");
        return block;
    }
}
