package com.Lilith.FMusic.dango.audio;

import java.nio.ByteBuffer;

/** Control/producer entry points only. Native device callbacks never enter Java. */
public final class JniAudio {
    private JniAudio() {}
    public static native int version();
    public static native String devices(int mode);
    public static native long open(int mode, String device, int rate, int channels, int bufferMs);
    public static native int write(long handle, ByteBuffer pcm, int bytes);
    public static native void control(long handle, int command, float value);
    public static native void stats(long handle, long[] values);
    public static native void close(long handle);
}
