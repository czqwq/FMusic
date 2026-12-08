package com.Lilith.FMusic.netapi.obj.music.trialinfo;

import java.util.List;

import com.Lilith.FMusic.network.PointSongQuality;

public class TrialInfoObj {

    private List<song> data;

    public boolean isTrial() {
        if (data.size() == 0) return false;
        song song = data.get(0);
        return song.getCode() != 200;
    }

    public freeTrialInfo getFreeTrialInfo() {
        song song = data.get(0);
        return song.getFreeTrialInfo() == null ? new freeTrialInfo() {

            {
                this.setEnd(30);
            }
        } : song.getFreeTrialInfo();
    }

    public String getUrl() {
        if (data == null || data.isEmpty() || data.get(0) == null) return null;
        song song = data.get(0);
        return song.getUrl();
    }

    public String getFullQualityUrl(PointSongQuality quality) {
        if (getUrl() == null) return null;
        song audio = data.get(0);
        if (audio.getCode() != 200 || audio.getFreeTrialInfo() != null) return null;
        return audio.matches(quality) ? audio.getUrl() : null;
    }
}

class song {

    private freeTrialInfo freeTrialInfo;
    private int code;
    private String url;
    private String type;
    private String level;
    private long br;

    boolean matches(PointSongQuality quality) {
        switch (quality) {
            case STANDARD:
                return "standard".equalsIgnoreCase(level) || (br > 0 && br < 192000);
            case HIGH:
                return "exhigh".equalsIgnoreCase(level) || (br >= 256000 && !"flac".equalsIgnoreCase(type));
            case LOSSLESS:
                return "flac".equalsIgnoreCase(type);
            default:
                return false;
        }
    }

    public String getUrl() {
        return url;
    }

    public int getCode() {
        return code;
    }

    public freeTrialInfo getFreeTrialInfo() {
        return freeTrialInfo;
    }
}
