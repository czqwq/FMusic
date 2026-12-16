package com.Lilith.FMusic.client.core.player.decoder.m4a;

import java.io.ByteArrayInputStream;
import java.io.Closeable;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.nio.file.Files;
import java.nio.file.Path;

import com.Lilith.FMusic.client.core.player.decoder.BuffPack;
import com.Lilith.FMusic.client.core.player.decoder.IDecoder;
import com.Lilith.FMusic.client.core.player.decoder.m4a.mp4.MP4Container;
import com.Lilith.FMusic.client.core.player.decoder.m4a.mp4.api.AudioTrack;
import com.Lilith.FMusic.client.core.player.decoder.m4a.mp4.api.Frame;
import com.Lilith.FMusic.client.core.player.decoder.m4a.mp4.api.Track;

public class M4ADecoder implements IDecoder {

    private final MP4Container container;
    private final AacPcmDecoder decoder;
    private final AudioTrack track;
    private BuffPack pending;
    private double pendingTime;
    private double targetTime;
    private boolean targetActive;
    private Path tempFile;

    public M4ADecoder(InputStream stream) throws IOException {
        this(open(stream));
    }

    public M4ADecoder(File file) throws IOException {
        this(open(new RandomAccessFile(file, "r")));
    }

    public static M4ADecoder open(byte[] data) throws IOException {
        try {
            return new M4ADecoder(new ByteArrayInputStream(data));
        } catch (MP4Container.RandomAccessRequired e) {
            Path path = Files.createTempFile("fmusic-m4a-", ".m4a");
            try {
                Files.write(path, data);
                M4ADecoder decoder = new M4ADecoder(path.toFile());
                decoder.tempFile = path;
                return decoder;
            } catch (IOException | RuntimeException failure) {
                try {
                    Files.deleteIfExists(path);
                } catch (IOException cleanup) {
                    failure.addSuppressed(cleanup);
                }
                throw failure;
            }
        }
    }

    private static MP4Container open(InputStream input) throws IOException {
        try {
            return new MP4Container(input);
        } catch (IOException | RuntimeException e) {
            closeOnError(input, e);
            throw e;
        }
    }

    private static MP4Container open(RandomAccessFile input) throws IOException {
        try {
            return new MP4Container(input);
        } catch (IOException | RuntimeException e) {
            closeOnError(input, e);
            throw e;
        }
    }

    private static void closeOnError(Closeable stream, Throwable failure) {
        try {
            stream.close();
        } catch (IOException e) {
            failure.addSuppressed(e);
        }
    }

    private M4ADecoder(MP4Container container) throws IOException {
        this.container = container;
        try {
            if (container.getMovie() != null) {
                for (Track candidate : container.getMovie()
                    .getTracks()) {
                    if (!(candidate instanceof AudioTrack) || candidate.getCodec() != AudioTrack.AudioCodec.AAC)
                        continue;
                    byte[] config = candidate.getDecoderSpecificInfo();
                    if (config == null || config.length == 0) continue;
                    decoder = new AacPcmDecoder(config);
                    track = (AudioTrack) candidate;
                    return;
                }
            }
            throw new IOException("no AAC audio track in MP4");
        } catch (IOException | RuntimeException e) {
            closeOnError(container::close, e);
            throw e;
        }
    }

    public boolean hasFrames() {
        return track.hasMoreFrames();
    }

    public boolean requiresSequentialSeek() {
        return !track.hasRandomAccess();
    }

    @Override
    public BuffPack decodeFrame() throws Exception {
        while (true) {
            BuffPack pcm;
            if (pending != null) {
                pcm = pending;
                pending = null;
                pcm = trimToTarget(pcm, pendingTime);
            } else {
                Frame frame = track.readNextFrame();
                if (frame == null) return null;
                pcm = trimToTarget(decoder.decode(frame.getData()), frame.getTime());
            }
            if (targetActive && pcm.len == 0) continue;
            return pcm;
        }
    }

    private BuffPack trimToTarget(BuffPack pcm, double frameTime) {
        if (!targetActive) return pcm;
        int channels = decoder.channels;
        int bytesPerFrame = channels * 2;
        int sampleFrames = pcm.len / bytesPerFrame;
        long trimFrames = (long) Math.ceil(Math.max(0d, targetTime - frameTime) * decoder.rate - 1e-9d);
        if (trimFrames <= 0) {
            targetActive = false;
            return pcm;
        }
        if (trimFrames >= sampleFrames) {
            pcm.len = 0;
            return pcm;
        }
        int skippedBytes = Math.toIntExact(trimFrames * bytesPerFrame);
        int remaining = pcm.len - skippedBytes;
        System.arraycopy(pcm.buff, skippedBytes, pcm.buff, 0, remaining);
        pcm.len = remaining;
        targetActive = false;
        return pcm;
    }

    @Override
    public void close() throws Exception {
        try {
            container.close();
        } finally {
            if (tempFile != null) Files.deleteIfExists(tempFile);
        }
    }

    @Override
    public boolean set() throws Exception {
        if (pending == null && decoder.rate == 0) {
            Frame frame = track.readNextFrame();
            if (frame != null) {
                pendingTime = frame.getTime();
                pending = decoder.decode(frame.getData());
            }
        }
        return decoder.rate > 0;
    }

    @Override
    public int getOutputFrequency() {
        return decoder.rate != 0 ? decoder.rate : track.getSampleRate();
    }

    @Override
    public int getOutputChannels() {
        return decoder.channels != 0 ? decoder.channels : track.getChannelCount();
    }

    @Override
    public void set(int time) throws IOException {
        targetTime = Math.max(0, time) / 1000d;
        if (targetTime == 0 && pending != null) {
            targetActive = false;
            return;
        }
        if (track.hasRandomAccess()) {
            track.seekBefore(targetTime, 2);
            pending = null;
            decoder.reset();
        } else {
            double earliest = pending != null ? pendingTime
                : track.hasMoreFrames() ? track.getNextTimeStamp() : track.getDuration();
            if (targetTime + 1e-9d < earliest) {
                throw new IOException("Cannot seek backwards on a streaming MP4 input");
            }
        }
        targetActive = targetTime > 0;
    }
}
