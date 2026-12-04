package com.Lilith.FMusic.media;

import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.file.Files;
import java.nio.file.Path;

import javazoom.jl.decoder.Bitstream;
import javazoom.jl.decoder.Header;

/** Reads duration without an audio device or any Minecraft client classes. */
public final class AudioMetadata {

    private AudioMetadata() {}

    public static long duration(Path path) throws IOException {
        long ms;
        try (RandomAccessFile file = new RandomAccessFile(path.toFile(), "r")) {
            if (file.length() < 16) throw new IOException("fmusic.media.format");
            int magic = file.readInt();
            if (magic == 0x664C6143) {
                if ((file.readUnsignedByte() & 127) != 0) throw new IOException("fmusic.media.format");
                int size = (file.readUnsignedByte() << 16) | (file.readUnsignedByte() << 8) | file.readUnsignedByte();
                if (size != 34) throw new IOException("fmusic.media.format");
                file.seek(18);
                long info = file.readLong();
                long rate = info >>> 44;
                ms = rate == 0 ? 0 : (info & 0xFFFFFFFFFL) * 1000 / rate;
            } else if (magic == 0x4F676753) {
                ms = vorbis(file);
            } else {
                file.seek(4);
                ms = file.readInt() == 0x66747970 ? mp4(file, 0, file.length()) : mp3(path);
            }
        }
        if (ms <= 0 || ms > 24 * 60 * 60 * 1000L) throw new IOException("fmusic.media.format");
        return ms;
    }

    private static long mp3(Path path) throws IOException {
        double ms = 0;
        try (BufferedInputStream in = new BufferedInputStream(Files.newInputStream(path))) {
            Bitstream stream = new Bitstream(in);
            try {
                Header header;
                while ((header = stream.readFrame()) != null) {
                    ms += header.ms_per_frame();
                    stream.closeFrame();
                }
            } catch (Exception e) {
                throw new IOException("fmusic.media.format", e);
            } finally {
                stream.close();
            }
        } catch (javazoom.jl.decoder.BitstreamException e) {
            throw new IOException("fmusic.media.format", e);
        }
        return Math.round(ms);
    }

    private static long vorbis(RandomAccessFile file) throws IOException {
        long rate = 0, samples = 0;
        int serial = 0;
        boolean first = true;
        file.seek(0);
        while (file.getFilePointer() + 27 <= file.length()) {
            if (file.readInt() != 0x4F676753 || file.readUnsignedByte() != 0)
                throw new IOException("fmusic.media.format");
            file.readUnsignedByte();
            long granule = Long.reverseBytes(file.readLong());
            int pageSerial = Integer.reverseBytes(file.readInt());
            file.skipBytes(8);
            int count = file.readUnsignedByte(), size = 0;
            for (int i = 0; i < count; i++) size += file.readUnsignedByte();
            long start = file.getFilePointer();
            if (first) {
                if (size < 30 || file.readUnsignedByte() != 1) throw new IOException("fmusic.media.format");
                byte[] signature = new byte[6];
                file.readFully(signature);
                if (!java.util.Arrays.equals(signature, new byte[] { 'v', 'o', 'r', 'b', 'i', 's' }))
                    throw new IOException("fmusic.media.format");
                file.skipBytes(5);
                rate = Integer.reverseBytes(file.readInt()) & 0xFFFFFFFFL;
                serial = pageSerial;
                first = false;
            }
            if (pageSerial == serial && granule >= 0) samples = Math.max(samples, granule);
            if (start + size > file.length()) throw new IOException("fmusic.media.format");
            file.seek(start + size);
        }
        return rate == 0 ? 0 : samples * 1000 / rate;
    }

    private static long mp4(RandomAccessFile file, long start, long end) throws IOException {
        for (long pos = start; pos + 8 <= end;) {
            file.seek(pos);
            long size = file.readInt() & 0xFFFFFFFFL;
            int type = file.readInt();
            long header = 8;
            if (size == 1) {
                size = file.readLong();
                header = 16;
            }
            if (size == 0) size = end - pos;
            if (size < header || size > end - pos) throw new IOException("fmusic.media.format");
            if (type == 0x6D6F6F76) return mp4(file, pos + header, pos + size);
            if (type == 0x6D766864) {
                int version = file.readUnsignedByte();
                if (version > 1 || size < header + (version == 1 ? 32 : 20))
                    throw new IOException("fmusic.media.format");
                file.skipBytes(version == 1 ? 19 : 11);
                long scale = file.readInt() & 0xFFFFFFFFL;
                long duration = version == 1 ? file.readLong() : file.readInt() & 0xFFFFFFFFL;
                return scale == 0 || duration < 0 ? 0 : (long) (duration * 1000.0 / scale);
            }
            pos += size;
        }
        return 0;
    }
}
