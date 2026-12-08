package com.Lilith.FMusic.server.core.music;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

import com.Lilith.FMusic.codec.KtvLyricObj;
import com.Lilith.FMusic.server.core.objs.music.LyricItemObj;

public class LyricSave {

    private static final AtomicLong REVISIONS = new AtomicLong();
    protected boolean haveLyric;
    protected LyricItemObj now;
    private Map<Long, LyricItemObj> lyric;
    private Map<Long, KtvLyricObj> klyric;
    private KtvLyricObj ktvNow;
    private volatile long revision = REVISIONS.incrementAndGet();

    public LyricSave() {
        haveLyric = false;
        lyric = new HashMap<>();
    }

    public KtvLyricObj getKtvNow() {
        return ktvNow;
    }

    public LyricItemObj getNow() {
        return now;
    }

    public void setKlyric(Map<Long, KtvLyricObj> klyric) {
        this.klyric = klyric;
    }

    public boolean isHaveLyric() {
        return haveLyric;
    }

    public void setHaveLyric(boolean haveLyric) {
        this.haveLyric = haveLyric;
    }

    public String getLyric() {
        return now == null || now.lyric == null ? "" : now.lyric;
    }

    public void setLyric(Map<Long, LyricItemObj> lyric) {
        this.lyric = lyric;
        revision = REVISIONS.incrementAndGet();
    }

    public long getRevision() {
        return revision;
    }

    public String getTlyric() {
        return now == null || now.tlyric == null ? "" : now.tlyric;
    }

    /** A bounded, sorted view for clients that render a lyric list. */
    public List<LyricItemObj> getLines() {
        if (lyric == null || lyric.isEmpty()) return Collections.emptyList();
        List<LyricItemObj> lines = new ArrayList<>(lyric.values());
        lines.sort((a, b) -> Long.compare(a.start, b.start));
        return lines.size() <= 2048 ? lines : new ArrayList<>(lines.subList(0, 2048));
    }

    public boolean ktvGetNext(long time) {
        if (klyric == null) return false;

        KtvLyricObj temp = klyric.get(time);
        if (temp != null) {
            ktvNow = temp;
            return true;
        }

        return false;
    }

    public boolean lyricGetNext(long playNow) {
        if (lyric == null) return false;

        LyricItemObj temp = lyric.get(playNow);
        if (temp != null && now != temp) {
            if (ktvNow != null) {
                long time = Math.abs(ktvNow.start - temp.start);
                KtvLyricObj.KtvItem start = ktvNow.items.get(0);
                if (time > 500 && (start != null && !temp.lyric.startsWith(start.key))) {
                    ktvNow = null;
                }
            }

            now = temp.copy();
            if (now.tlyric == null) {
                now.tlyric = "";
            }
            return true;
        }

        return false;
    }
}
