package com.Lilith.FMusic.network;

/** Preferred source quality for a single listener. SERVER uses the original broadcast URL. */
public enum PointSongQuality {

    SERVER("Server default"),
    STANDARD("Standard"),
    HIGH("High quality"),
    LOSSLESS("Lossless");

    public final String label;

    PointSongQuality(String label) {
        this.label = label;
    }
}
