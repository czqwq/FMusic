package com.Lilith.FMusic.client.core.objs;

import java.util.Collections;
import java.util.Map;

public class PlayTaskObj {

    public String url;
    public int time;
    public long positionAtNanos = System.nanoTime();
    public Map<String, String> headers = Collections.emptyMap();
}
