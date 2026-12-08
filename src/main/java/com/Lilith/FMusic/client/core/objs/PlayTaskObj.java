package com.Lilith.FMusic.client.core.objs;

import java.util.Collections;
import java.util.Map;

public class PlayTaskObj {

    public String url;
    public String originalUrl;
    public boolean syncPosition;
    public int outputRetries;
    public int time;
    public long positionAtNanos = System.nanoTime();
    public Map<String, String> originalHeaders = Collections.emptyMap();
    public Map<String, String> headers = Collections.emptyMap();
}
