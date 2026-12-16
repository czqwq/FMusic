package com.Lilith.FMusic.client.core.player.decoder.m4a;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import com.Lilith.FMusic.client.core.player.decoder.BuffPack;
import com.Lilith.FMusic.client.core.player.decoder.IDecoder;
import com.Lilith.FMusic.client.core.player.decoder.m4a.mp4.MP4Container;
import com.Lilith.FMusic.client.core.player.decoder.m4a.mp4.api.AudioTrack;
import com.Lilith.FMusic.client.core.player.decoder.m4a.mp4.api.Track;
import com.Lilith.FMusic.client.core.player.decoder.m4a.mp4.boxes.Box;
import com.Lilith.FMusic.client.core.player.decoder.m4a.mp4.boxes.BoxTypes;
import com.Lilith.FMusic.client.core.player.decoder.m4a.mp4.boxes.impl.TrackExtendsBox;

/**
 * 分片 MP4（fMP4）音频解码器。
 * <p>
 * B 站返回的 DASH 音频把样本索引放在各个 moof 分片里，普通 MP4 的样本表为空，
 * 现有 M4ADecoder 因此读不到任何帧。本类改为读取初始化区拿到音轨与 AAC 配置，
 * 再按分片里的 trun 记录定位样本，复用同一套 AAC 解码。
 */
public class FragmentedM4ADecoder implements IDecoder {

    private static final int MAX_SAMPLE_SIZE = 1 << 20;
    private static final int MAX_SAMPLES = 1_000_000;

    private final RandomAccessFile file;
    private final AacPcmDecoder decoder;
    private final int sampleRate;
    private final int channels;
    private final long trackId;
    private final long timeScale;
    private final File ownedTemp;
    private final List<Sample> samples = new ArrayList<Sample>();

    private int current;
    private BuffPack pending;
    private long nextTime;
    private long targetTime;
    private boolean targetActive;
    private long defaultDuration;
    private long defaultSize;

    public FragmentedM4ADecoder(File source) throws IOException {
        this(source, null);
    }

    /** Decode an in-memory fMP4 response while retaining the existing random-access parser. */
    public FragmentedM4ADecoder(byte[] source) throws IOException {
        this(writeTemp(source));
    }

    private FragmentedM4ADecoder(TempFile source) throws IOException {
        this(source.file, source.file);
    }

    private FragmentedM4ADecoder(File source, File ownedTemp) throws IOException {
        this.file = openFile(source, ownedTemp);
        this.ownedTemp = ownedTemp;
        try {
            byte[] config = null;
            int rate = 0;
            int channel = 0;
            long id = 0;
            long scale = 0L;
            MP4Container container = new MP4Container(file);
            if (container.getMovie() != null) {
                for (Track track : container.getMovie()
                    .getTracks()) {
                    if (!(track instanceof AudioTrack) || track.getCodec() != AudioTrack.AudioCodec.AAC) {
                        continue;
                    }
                    AudioTrack audio = (AudioTrack) track;
                    config = audio.getDecoderSpecificInfo();
                    if (config == null || config.length == 0) {
                        throw new IOException("audio track has no decoder config");
                    }
                    rate = audio.getSampleRate();
                    channel = audio.getChannelCount();
                    id = Integer.toUnsignedLong(audio.getTrackId());
                    scale = audio.getTimeScale();
                    break;
                }
            }
            if (config == null || rate <= 0 || channel <= 0 || scale <= 0L) {
                throw new IOException("No usable AAC track in fragmented MP4");
            }
            this.decoder = new AacPcmDecoder(config);
            this.sampleRate = rate;
            this.channels = channel;
            this.timeScale = scale;
            this.trackId = id;
            readDefaults(container);
            readFragments();
            if (samples.isEmpty()) {
                throw new IOException("fragmented mp4 has no audio samples");
            }
        } catch (IOException e) {
            closeOwned();
            throw e;
        } catch (RuntimeException e) {
            closeOwned();
            throw new IOException("cannot read fragmented mp4: " + e, e);
        }
    }

    private static RandomAccessFile openFile(File source, File ownedTemp) throws IOException {
        try {
            return new RandomAccessFile(source, "r");
        } catch (IOException e) {
            if (ownedTemp != null && !ownedTemp.delete()) ownedTemp.deleteOnExit();
            throw e;
        }
    }

    private static TempFile writeTemp(byte[] source) throws IOException {
        if (source == null || source.length == 0) throw new IOException("empty fragmented mp4");
        File file = File.createTempFile("fmusic-fmp4-", ".m4a");
        try (FileOutputStream out = new FileOutputStream(file)) {
            out.write(source);
        } catch (IOException e) {
            if (!file.delete()) file.deleteOnExit();
            throw e;
        }
        return new TempFile(file);
    }

    private void closeOwned() {
        try {
            file.close();
        } catch (IOException ignored) {}
        if (ownedTemp != null && ownedTemp.exists() && !ownedTemp.delete()) ownedTemp.deleteOnExit();
    }

    private void readDefaults(MP4Container container) {
        for (Box box : container.getBoxes()) {
            if (box.getType() != BoxTypes.MOVIE_BOX) continue;
            Box mvex = box.getChild(BoxTypes.MOVIE_EXTENDS_BOX);
            if (mvex == null) continue;
            for (Box entry : mvex.getChildren()) {
                if (!(entry instanceof TrackExtendsBox)) continue;
                TrackExtendsBox defaults = (TrackExtendsBox) entry;
                if (defaults.getTrackID() != trackId) continue;
                defaultDuration = defaults.getDefaultSampleDuration();
                defaultSize = defaults.getDefaultSampleSize();
                return;
            }
        }
    }

    public static boolean isFragmented(File source) throws IOException {
        try (RandomAccessFile file = new RandomAccessFile(source, "r")) {
            long length = file.length();
            while (file.getFilePointer() < length) {
                long start = file.getFilePointer();
                long size = Integer.toUnsignedLong(file.readInt());
                int type = file.readInt();
                long header = 8;
                if (size == 1L) {
                    size = file.readLong();
                    header = 16;
                } else if (size == 0L) {
                    size = length - start;
                }
                if (size < header || size > length - start) throw new IOException("Invalid MP4 box length");
                if (type == 0x6d6f6f66) return true; // moof
                file.seek(start + size);
            }
            return false;
        }
    }

    private void readFragments() throws IOException {
        long length = file.length();
        long offset = 0L;
        while (offset < length) {
            file.seek(offset);
            long size = readUInt32();
            String type = readType();
            long end;
            if (size == 1L) {
                size = readUInt64();
                if (size < 16L) {
                    throw new IOException("bad box size");
                }
                end = offset + size;
            } else if (size == 0L) {
                end = length;
            } else {
                if (size < 8L) {
                    throw new IOException("bad box size");
                }
                end = offset + size;
            }
            if (end > length || end <= offset) {
                throw new IOException("box out of range");
            }
            if ("moof".equals(type)) {
                parseMoof(offset, end);
            }
            offset = end;
        }
    }

    private void parseMoof(long start, long end) throws IOException {
        while (file.getFilePointer() < end) {
            long offset = file.getFilePointer();
            long size = readUInt32();
            String type = readType();
            if (size < 8L || offset + size > end) {
                throw new IOException("bad box in moof");
            }
            if ("traf".equals(type)) {
                parseTraf(start, offset + size);
            }
            file.seek(offset + size);
        }
    }

    private void parseTraf(long moofStart, long end) throws IOException {
        long size = defaultSize;
        long duration = defaultDuration;
        long baseOffset = -1L;
        long cursor = -1L;
        boolean audio = false;
        while (file.getFilePointer() < end) {
            long offset = file.getFilePointer();
            long boxSize = readUInt32();
            String type = readType();
            if (boxSize < 8L || offset + boxSize > end) {
                throw new IOException("bad box in traf");
            }
            long boxEnd = offset + boxSize;
            if ("tfhd".equals(type)) {
                readUInt8();
                long flags = readUInt24();
                audio = readUInt32() == trackId;
                if ((flags & 0x1L) != 0L) {
                    baseOffset = readUInt64();
                }
                if ((flags & 0x2L) != 0L) {
                    readUInt32();
                }
                if ((flags & 0x8L) != 0L) {
                    duration = readUInt32();
                }
                if ((flags & 0x10L) != 0L) {
                    size = readUInt32();
                }
                if ((flags & 0x20L) != 0L) {
                    readUInt32();
                }
            } else if ("tfdt".equals(type) && audio) {
                int version = readUInt8();
                readUInt24();
                if (version > 1) throw new IOException("Invalid fragment time version");
                long time = version == 1 ? readUInt64() : readUInt32();
                if (time < 0 || !samples.isEmpty() && time < samples.get(samples.size() - 1).time) {
                    throw new IOException("Fragment decode times are out of order");
                }
                nextTime = time;
            } else if ("trun".equals(type) && audio) {
                readUInt8();
                long flags = readUInt24();
                long count = readUInt32();
                if (count > MAX_SAMPLES - samples.size()) throw new IOException("Too many audio samples");
                long dataOffset = 0L;
                if ((flags & 0x1L) != 0L) {
                    dataOffset = readInt32();
                }
                if ((flags & 0x4L) != 0L) {
                    readUInt32();
                }
                // trun 的 data_offset 以 moof 起点为基准
                if ((flags & 0x1L) != 0L || cursor < 0L) {
                    cursor = (baseOffset >= 0L ? baseOffset : moofStart) + dataOffset;
                }
                long length = file.length();
                for (long i = 0L; i < count; i++) {
                    long sampleSize = size;
                    long sampleDuration = duration;
                    if ((flags & 0x100L) != 0L) {
                        sampleDuration = readUInt32();
                    }
                    if ((flags & 0x200L) != 0L) {
                        sampleSize = readUInt32();
                    }
                    if ((flags & 0x400L) != 0L) {
                        readUInt32();
                    }
                    if ((flags & 0x800L) != 0L) {
                        readUInt32();
                    }
                    if (sampleSize <= 0L || sampleSize > MAX_SAMPLE_SIZE) {
                        throw new IOException("bad sample size " + sampleSize);
                    }
                    if (file.getFilePointer() > boxEnd || cursor < 0L || cursor > length - sampleSize) {
                        throw new IOException("sample out of file");
                    }
                    if (sampleDuration == 0) sampleDuration = Math.max(1L, 1024L * timeScale / sampleRate);
                    if (sampleDuration > Long.MAX_VALUE - nextTime) throw new IOException("Invalid fragment duration");
                    samples.add(new Sample(cursor, (int) sampleSize, nextTime));
                    cursor += sampleSize;
                    nextTime += sampleDuration;
                }
            }
            if (file.getFilePointer() > boxEnd) throw new IOException("Incomplete " + type + " box");
            file.seek(boxEnd);
        }
    }

    private long readUInt32() throws IOException {
        return file.readInt() & 0xFFFFFFFFL;
    }

    private int readInt32() throws IOException {
        return file.readInt();
    }

    private long readUInt64() throws IOException {
        return file.readLong();
    }

    private long readUInt24() throws IOException {
        int a = file.readUnsignedByte();
        int b = file.readUnsignedByte();
        int c = file.readUnsignedByte();
        return ((long) a << 16) | ((long) b << 8) | c;
    }

    private int readUInt8() throws IOException {
        return file.readUnsignedByte();
    }

    private String readType() throws IOException {
        byte[] buf = new byte[4];
        file.readFully(buf);
        return new String(buf, StandardCharsets.ISO_8859_1);
    }

    @Override
    public BuffPack decodeFrame() throws Exception {
        while (true) {
            if (pending != null) {
                BuffPack result = pending;
                pending = null;
                if (targetActive && result.len == 0) continue;
                return result;
            }
            if (current >= samples.size()) return null;
            Sample sample = samples.get(current++);
            byte[] data = new byte[sample.size];
            file.seek(sample.offset);
            file.readFully(data);
            BuffPack pcm = trimToTarget(decoder.decode(data), sample.time);
            if (targetActive && pcm.len == 0) continue;
            return pcm;
        }
    }

    @Override
    public void close() throws Exception {
        closeOwned();
    }

    @Override
    public boolean set() throws Exception {
        if (pending == null && decoder.rate == 0) pending = decodeFrame();
        return decoder.rate > 0;
    }

    @Override
    public int getOutputFrequency() {
        return decoder.rate != 0 ? decoder.rate : sampleRate;
    }

    @Override
    public int getOutputChannels() {
        return decoder.channels != 0 ? decoder.channels : channels;
    }

    @Override
    public void set(int time) {
        seekMillis(time);
    }

    public long seekMillis(int time) {
        pending = null;
        long first = samples.get(0).time;
        long nonnegativeMillis = Math.max(0, time);
        long ticks = nonnegativeMillis / 1000L * timeScale + nonnegativeMillis % 1000L * timeScale / 1000L;
        targetTime = first + Math.min(nextTime - first, ticks);
        targetActive = time > 0;
        decoder.reset();
        if (targetTime >= nextTime) {
            current = samples.size();
            return (long) ((nextTime - first) * 1000d / timeScale);
        }
        int low = 0;
        int high = samples.size();
        while (low < high) {
            int mid = (low + high) >>> 1;
            if (samples.get(mid).time <= targetTime) low = mid + 1;
            else high = mid;
        }
        int containing = Math.max(0, low - 1);
        current = Math.max(0, containing - 2);
        return (long) ((samples.get(current).time - first) * 1000d / timeScale);
    }

    private BuffPack trimToTarget(BuffPack pcm, long sampleTime) {
        if (!targetActive) return pcm;
        int bytesPerFrame = decoder.channels * 2;
        int frameCount = pcm.len / bytesPerFrame;
        long delta = targetTime - sampleTime;
        long trimFrames = delta <= 0 ? 0
            : (long) Math.ceil((double) delta * decoder.rate / timeScale - 1e-9d);
        if (trimFrames <= 0) {
            targetActive = false;
            return pcm;
        }
        if (trimFrames >= frameCount) {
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

    private static final class Sample {

        private final long offset;
        private final int size;
        private final long time;

        private Sample(long offset, int size, long time) {
            this.offset = offset;
            this.size = size;
            this.time = time;
        }
    }

    private static final class TempFile {

        private final File file;

        private TempFile(File file) {
            this.file = file;
        }
    }
}
