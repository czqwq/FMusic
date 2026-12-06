package com.Lilith.FMusic.dango.audio;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.IntBuffer;
import java.util.ArrayDeque;
import java.util.List;

/**
 * Standalone PCM sink. Its process has its own ALSOFT_DRIVERS, native library and context, so selecting
 * WASAPI/DirectSound never changes Minecraft's current OpenAL context or global backend.
 * Uses reflection to keep LWJGL3 optional for the Java 8/LWJGL2 build and dedicated servers.
 */
public final class OpenAlWorker {
    public static final int WRITE = 1, START = 2, STOP = 3, GAIN = 4, DRAIN = 5, FLUSH = 6, CLOSE = 7, STATUS = 8;
    private static final int SOURCE_STATE = 0x1010, PLAYING = 0x1012, PAUSED = 0x1013, STOPPED = 0x1014, PROCESSED = 0x1016;
    private static final int SAMPLE_OFFSET = 0x1025, BUFFER = 0x1009, CONNECTED = 0x313;

    private final Class<?> alc = Class.forName("org.lwjgl.openal.ALC10");
    private final Class<?> al = Class.forName("org.lwjgl.openal.AL10");
    private final Method getSource = al.getMethod("alGetSourcei", int.class, int.class);
    private final Method queue = al.getMethod("alSourceQueueBuffers", int.class, int.class);
    private final Method unqueue = al.getMethod("alSourceUnqueueBuffers", int.class);
    private final Method bufferData = al.getMethod("alBufferData", int.class, int.class, ByteBuffer.class, int.class);
    private final Method play = al.getMethod("alSourcePlay", int.class);
    private final Method pause = al.getMethod("alSourcePause", int.class);
    private final Method stop = al.getMethod("alSourceStop", int.class);
    private final Method error = al.getMethod("alGetError");
    private final ArrayDeque<Integer> free = new ArrayDeque<>();
    private final ArrayDeque<Integer> frames = new ArrayDeque<>();
    private final ArrayDeque<Integer> allocated = new ArrayDeque<>();
    private long device, context, played, queuedFrames;
    private int source, rate, channels, maxBuffers, prebufferFrames, underruns, starts;
    private boolean running, disconnectExtension, priming = true;
    private ByteBuffer pcm;

    private OpenAlWorker() throws Exception {}

    public static void main(String[] args) throws Exception {
        DataOutputStream out = new DataOutputStream(new BufferedOutputStream(System.out));
        OpenAlWorker worker = null;
        try {
            // ALC's static initializer loads the native library. Do not initialize the game shim here.
            Class<?> alcClass = Class.forName("org.lwjgl.openal.ALC");
            Class<?> alc10 = Class.forName("org.lwjgl.openal.ALC10");
            if ("list".equals(args[0])) {
                @SuppressWarnings("unchecked")
                List<String> devices = (List<String>) Class.forName("org.lwjgl.openal.ALUtil")
                    .getMethod("getStringList", long.class, int.class).invoke(null, 0L, 0x1013);
                out.writeBoolean(true);
                out.writeInt(devices == null ? 0 : devices.size());
                if (devices != null) for (String name : devices) out.writeUTF(name);
                out.flush();
                return;
            }
            worker = new OpenAlWorker();
            worker.rate = Integer.parseInt(args[1]);
            worker.channels = Integer.parseInt(args[2]);
            int bufferMs = Math.max(200, Math.min(2000, Integer.parseInt(args[3])));
            worker.maxBuffers = (bufferMs + 19) / 20;
            worker.prebufferFrames = worker.rate * Math.min(200, bufferMs / 2) / 1000;
            worker.pcm = ByteBuffer.allocateDirect(Math.max(1, worker.rate / 50) * worker.channels * 2)
                .order(ByteOrder.nativeOrder());
            DataInputStream in = new DataInputStream(new BufferedInputStream(System.in));
            String name = in.readUTF();
            worker.device = (Long) alc10.getMethod("alcOpenDevice", CharSequence.class)
                .invoke(null, name.isEmpty() ? null : name);
            if (worker.device == 0) throw new IllegalStateException("OpenAL could not open the selected output device");
            Object deviceCaps = alcClass.getMethod("createCapabilities", long.class).invoke(null, worker.device);
            worker.context = (Long) alc10.getMethod("alcCreateContext", long.class, IntBuffer.class)
                .invoke(null, worker.device, null);
            if (worker.context == 0) throw new IllegalStateException("OpenAL could not create the audio context");
            if (!(Boolean) alc10.getMethod("alcMakeContextCurrent", long.class).invoke(null, worker.context))
                throw new IllegalStateException("OpenAL could not bind the audio context");
            Class.forName("org.lwjgl.openal.AL").getMethod("createCapabilities", deviceCaps.getClass()).invoke(null, deviceCaps);
            worker.disconnectExtension = (Boolean) alc10.getMethod("alcIsExtensionPresent", long.class, CharSequence.class)
                .invoke(null, worker.device, "ALC_EXT_disconnect");
            worker.source = (Integer) worker.al.getMethod("alGenSources").invoke(null);
            worker.al.getMethod("alSourcei", int.class, int.class, int.class).invoke(null, worker.source, 0x202, 1);
            worker.al.getMethod("alSourcef", int.class, int.class, float.class).invoke(null, worker.source, 0x1021, 0f);
            worker.check();
            worker.reply(out);
            while (true) {
                int command;
                try { command = in.readUnsignedByte(); } catch (EOFException closed) { return; }
                switch (command) {
                    case WRITE:
                        int length = in.readInt();
                        if (length < 0 || length > 1024 * 1024 || length % (worker.channels * 2) != 0)
                            throw new IllegalArgumentException("Invalid PCM block size");
                        byte[] bytes = new byte[length];
                        in.readFully(bytes);
                        worker.write(bytes);
                        break;
                    case START:
                        worker.running = true;
                        worker.ensurePlaying(false);
                        break;
                    case STOP:
                        worker.running = false;
                        worker.pause.invoke(null, worker.source);
                        break;
                    case GAIN:
                        worker.al.getMethod("alSourcef", int.class, int.class, float.class)
                            .invoke(null, worker.source, 0x100A, in.readFloat());
                        break;
                    case DRAIN:
                        // Submit the final partial block, including songs shorter than the prebuffer.
                        worker.submit();
                        worker.ensurePlaying(true);
                        while (!worker.frames.isEmpty()) {
                            worker.reclaim();
                            worker.ensurePlaying(true);
                            worker.check();
                            if (!worker.frames.isEmpty()) Thread.sleep(5);
                        }
                        break;
                    case FLUSH:
                        worker.stop.invoke(null, worker.source);
                        worker.reclaim();
                        worker.al.getMethod("alSourcei", int.class, int.class, int.class)
                            .invoke(null, worker.source, BUFFER, 0);
                        // A stopped source marks newly queued buffers processed. Reset to INITIAL
                        // before collecting the next prebuffer, or refill would discard fresh PCM.
                        worker.al.getMethod("alSourceRewind", int.class).invoke(null, worker.source);
                        worker.frames.clear();
                        worker.played = 0;
                        worker.queuedFrames = 0;
                        worker.pcm.clear();
                        worker.priming = true;
                        break;
                    case STATUS:
                        break;
                    case CLOSE:
                        worker.reply(out);
                        return;
                    default: throw new IllegalArgumentException("Unknown audio command");
                }
                worker.reply(out);
            }
        } catch (Throwable failure) {
            Throwable cause = failure;
            while (cause.getCause() != null) cause = cause.getCause();
            out.writeBoolean(false);
            out.writeUTF(cause.toString());
            out.flush();
        } finally {
            if (worker != null) worker.close();
        }
    }

    private void write(byte[] bytes) throws Exception {
        for (int offset = 0; offset < bytes.length;) {
            // Decoder frames (and stretcher tails) are not OpenAL buffer boundaries. Accumulate
            // full 20 ms blocks so many tiny writes cannot shrink a one-second queue to 50 ms.
            int length = Math.min(pcm.remaining(), bytes.length - offset);
            pcm.put(bytes, offset, length);
            offset += length;
            if (!pcm.hasRemaining()) submit();
        }
    }

    private void submit() throws Exception {
        if (pcm.position() == 0) return;
        reclaim();
        if ((Integer) getSource.invoke(null, source, SOURCE_STATE) == STOPPED) {
            reclaim();
            if (!priming) underruns++;
            priming = true;
            al.getMethod("alSourceRewind", int.class).invoke(null, source);
        }
        while (free.isEmpty() && allocated.size() >= maxBuffers) {
            ensurePlaying(false);
            check();
            Thread.sleep(2);
            reclaim();
        }
        int buffer;
        if (free.isEmpty()) {
            buffer = (Integer) al.getMethod("alGenBuffers").invoke(null);
            allocated.add(buffer);
        } else buffer = free.removeFirst();
        int count = pcm.position() / (channels * 2);
        pcm.flip();
        bufferData.invoke(null, buffer, channels == 1 ? 0x1101 : 0x1103, pcm, rate);
        queue.invoke(null, source, buffer);
        frames.add(count);
        queuedFrames += count;
        pcm.clear();
        ensurePlaying(false);
        check();
    }

    private void ensurePlaying(boolean force) throws Exception {
        if (!running) return;
        int state = (Integer) getSource.invoke(null, source, SOURCE_STATE);
        if (state == PLAYING) return;
        if (frames.isEmpty()) return;
        if (state == STOPPED && !priming) {
            priming = true;
            underruns++;
        }
        if (state == PAUSED || force || queuedFrames >= prebufferFrames) {
            play.invoke(null, source);
            starts++;
            priming = false;
        }
    }

    private void reclaim() throws Exception {
        int count = (Integer) getSource.invoke(null, source, PROCESSED);
        while (count-- > 0) {
            free.add((Integer) unqueue.invoke(null, source));
            if (!frames.isEmpty()) {
                int countFrames = frames.removeFirst();
                played += countFrames;
                queuedFrames -= countFrames;
            }
        }
    }

    private void check() throws Exception {
        if ((Integer) error.invoke(null) != 0) throw new IllegalStateException("OpenAL playback failed");
        if (disconnectExtension && (Integer) alc.getMethod("alcGetInteger", long.class, int.class)
                .invoke(null, device, CONNECTED) == 0) throw new IllegalStateException("OpenAL output device disconnected");
    }

    private void reply(DataOutputStream out) throws Exception {
        reclaim();
        check();
        long offset = frames.isEmpty() ? 0 : (Integer) getSource.invoke(null, source, SAMPLE_OFFSET);
        out.writeBoolean(true);
        out.writeLong((played + offset) * 1_000_000L / rate);
        out.writeInt(underruns);
        out.writeInt(starts);
        out.writeLong(Math.max(0, queuedFrames - offset) + pcm.position() / (channels * 2));
        out.flush();
    }

    private void close() {
        try {
            if (source != 0) {
                stop.invoke(null, source);
                al.getMethod("alDeleteSources", int.class).invoke(null, source);
                for (int buffer : allocated) al.getMethod("alDeleteBuffers", int.class).invoke(null, buffer);
            }
        } catch (Throwable ignored) {
        } finally {
            try {
                if (context != 0) {
                    alc.getMethod("alcMakeContextCurrent", long.class).invoke(null, 0L);
                    alc.getMethod("alcDestroyContext", long.class).invoke(null, context);
                }
                if (device != 0) alc.getMethod("alcCloseDevice", long.class).invoke(null, device);
            } catch (Throwable ignored) {}
        }
    }
}
