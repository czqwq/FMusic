package com.Lilith.FMusic.server.core;

import java.util.Collections;
import java.util.List;
import java.util.Map;

import com.Lilith.FMusic.network.PointSongQuality;
import com.Lilith.FMusic.server.core.music.LyricSave;
import com.Lilith.FMusic.server.core.objs.music.HeaderRuleObj;
import com.Lilith.FMusic.server.core.objs.music.SearchPageObj;
import com.Lilith.FMusic.server.core.objs.music.SongInfoObj;
import com.Lilith.FMusic.server.core.utils.UrlHeaderMatcher;

/**
 * 音乐API接口 (保持旧版双参数 search, API 集成在模组内无需跟进 4.2.0 接口)
 */
public interface IMusicApi {

    String getId();

    SongInfoObj getMusic(String id, String player, boolean isList);

    SearchPageObj search(String[] args, boolean isDefault);

    void setList(String id, Object sender);

    LyricSave getLyric(String id);

    String getPlayUrl(String id);

    /** Return a full version at the requested source quality, or null to keep the broadcast audio. */
    default String getPlayUrl(String id, PointSongQuality quality) {
        return null;
    }

    boolean isBusy();

    String getMusicId(String arg);

    boolean checkId(String id);

    default List<HeaderRuleObj> getPlayHeaderRules() {
        return Collections.emptyList();
    }

    /** Public metadata required to download a track. Account credentials belong on the server. */
    default Map<String, String> getPlayHeaders(String id, String url) {
        return UrlHeaderMatcher.match(url, getPlayHeaderRules());
    }
}
