package com.Lilith.FMusic.server.core.music;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import net.kyori.adventure.text.Component;

import com.Lilith.FMusic.media.AudioMetadata;
import com.Lilith.FMusic.media.MediaBundle;
import com.Lilith.FMusic.server.core.FMusic;
import com.Lilith.FMusic.server.core.command.CommandEX;
import com.Lilith.FMusic.server.core.command.PermissionList;
import com.Lilith.FMusic.server.core.objs.music.LyricItemObj;
import com.Lilith.FMusic.server.core.objs.music.PlayerAddMusicObj;
import com.Lilith.FMusic.server.core.objs.music.SongInfoObj;
import com.Lilith.FMusic.server.core.saves.BanSave;

/** Direct media uses the regular queue, player limits, events, cost and server clock. */
public final class DirectMusic {

    private DirectMusic() {}

    public static void message(Object sender, String key) {
        FMusic.side.sendMessage(sender, Component.translatable(key));
    }

    public static boolean allowed(Object sender, String name) {
        if (FMusic.getConfig().needPermission
            && !FMusic.side.checkPermission(sender, PermissionList.PERMISSION_ADD_MUSIC)) {
            FMusic.side.sendMessage(sender, FMusic.getMessage().command.noPer);
            return false;
        }
        if (BanSave.checkBanPlayer(name)) {
            FMusic.side.sendMessage(sender, FMusic.getMessage().addMusic.playerBan);
            return false;
        }
        return true;
    }

    public static void url(Object sender, String name, String value) {
        try {
            URI uri = new URI(value);
            if (!("http".equalsIgnoreCase(uri.getScheme()) || "https".equalsIgnoreCase(uri.getScheme()))
                || uri.getHost() == null
                || uri.getUserInfo() != null) throw new IOException("fmusic.media.url_invalid");
            for (InetAddress address : InetAddress.getAllByName(uri.getHost())) {
                if (address.isAnyLocalAddress() || address.isLoopbackAddress()
                    || address.isLinkLocalAddress()
                    || address.isSiteLocalAddress()
                    || address.isMulticastAddress()) throw new IOException("fmusic.media.url_invalid");
            }
            Path temp = Files.createTempFile("fmusic-url-", ".audio");
            try {
                download(uri, temp);
                String path = uri.getPath();
                String title = path == null || path.endsWith("/") ? uri.getHost()
                    : path.substring(path.lastIndexOf('/') + 1);
                long length = AudioMetadata.duration(temp);
                FMusic.side.runTask(
                    () -> enqueue(sender, name, new Song(value, "url", title, name, length, value, null, null)));
            } finally {
                Files.deleteIfExists(temp);
            }
        } catch (Exception e) {
            FMusic.side.runTask(() -> message(sender, errorKey(e)));
        }
    }

    private static void download(URI uri, Path file) throws IOException {
        long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.MINUTES.toNanos(3);
        for (int redirects = 0; redirects < 6; redirects++) {
            if (!("http".equalsIgnoreCase(uri.getScheme()) || "https".equalsIgnoreCase(uri.getScheme()))
                || uri.getHost() == null
                || uri.getUserInfo() != null) throw new IOException("fmusic.media.url_invalid");
            for (InetAddress address : InetAddress.getAllByName(uri.getHost())) {
                if (address.isAnyLocalAddress() || address.isLoopbackAddress()
                    || address.isLinkLocalAddress()
                    || address.isSiteLocalAddress()
                    || address.isMulticastAddress()) throw new IOException("fmusic.media.url_invalid");
            }
            HttpURLConnection connection = (HttpURLConnection) uri.toURL()
                .openConnection();
            connection.setConnectTimeout(10000);
            connection.setReadTimeout(10000);
            connection.setInstanceFollowRedirects(false);
            connection.setRequestProperty("User-Agent", "FMusic");
            try {
                int status = connection.getResponseCode();
                if (status >= 300 && status < 400) {
                    String location = connection.getHeaderField("Location");
                    if (location == null) throw new IOException("fmusic.media.url_invalid");
                    uri = uri.resolve(location);
                    continue;
                }
                if (status != 200) throw new IOException("fmusic.media.download_failed");
                if (connection.getContentLengthLong() > MediaBundle.MAX_AUDIO)
                    throw new IOException("fmusic.media.too_large");
                try (InputStream in = connection.getInputStream(); OutputStream out = Files.newOutputStream(file)) {
                    byte[] buffer = new byte[16384];
                    int n;
                    long total = 0;
                    while ((n = in.read(buffer)) != -1) {
                        total += n;
                        if (total > MediaBundle.MAX_AUDIO) throw new IOException("fmusic.media.too_large");
                        if (System.nanoTime() > deadline) throw new IOException("fmusic.media.timeout");
                        out.write(buffer, 0, n);
                    }
                }
                return;
            } finally {
                connection.disconnect();
            }
        }
        throw new IOException("fmusic.media.url_invalid");
    }

    public static boolean enqueue(Object sender, String name, Song song) {
        if (!allowed(sender, name)) return false;
        if (PlayMusic.getListSize() >= FMusic.getConfig().limit.maxPlayList) {
            FMusic.side.sendMessage(sender, FMusic.getMessage().addMusic.listFull);
            return false;
        }
        if (PlayMusic.isPlayerMax(name)) {
            FMusic.side.sendMessage(sender, FMusic.getMessage().addMusic.playerToMany);
            return false;
        }
        if (BanSave.checkBanMusic(song.getId(), song.getApi())) {
            FMusic.side.sendMessage(sender, FMusic.getMessage().addMusic.banMusic);
            return false;
        }
        if (PlayMusic.haveMusic(song.getId(), song.getApi())) {
            FMusic.side.sendMessage(sender, FMusic.getMessage().addMusic.existMusic);
            return false;
        }
        if (FMusic.getConfig().limit.musicTimeLimit
            && song.getLength() / 1000 > FMusic.getConfig().limit.maxMusicTime) {
            FMusic.side.sendMessage(sender, FMusic.getMessage().addMusic.timeOut);
            return false;
        }
        if (!FMusic.side.needPlay(false)) {
            FMusic.side.sendMessage(sender, FMusic.getMessage().addMusic.noPlayer);
            return false;
        }
        PlayerAddMusicObj event = new PlayerAddMusicObj();
        event.sender = sender;
        event.id = song.getId();
        event.api = song.getApi();
        event.name = name;
        event.url = song.getPlayerUrl();
        if (FMusic.side.onMusicAdd(sender, event)) {
            FMusic.side.sendMessage(sender, FMusic.getMessage().addMusic.cancel);
            return false;
        }
        if (CommandEX.checkMoney(sender, name, FMusic.getConfig().cost.addMusicCost)
            || CommandEX.cost(sender, name, FMusic.getConfig().cost.addMusicCost, FMusic.getMessage().cost.addMusic))
            return false;
        BanSave.removeMutePlayer(name);
        PlayMusic.addDirect(song);
        FMusic.side.sendMessage(sender, FMusic.getMessage().addMusic.success);
        return true;
    }

    public static String errorKey(Exception error) {
        String key = error.getMessage();
        return key != null && key.startsWith("fmusic.media.") ? key : "fmusic.media.failed";
    }

    public static LyricSave lyrics(Path path) throws IOException {
        LyricSave save = new LyricSave();
        if (path == null) return save;
        byte[] bytes = Files.readAllBytes(path);
        String text;
        try {
            text = StandardCharsets.UTF_8.newDecoder()
                .decode(java.nio.ByteBuffer.wrap(bytes))
                .toString();
        } catch (java.nio.charset.CharacterCodingException e) {
            text = new String(bytes, java.nio.charset.Charset.forName("GB18030"));
        }
        Pattern stamp = Pattern.compile("\\[(\\d{1,4}):(\\d{2})(?:[.:](\\d{1,3}))?\\]");
        Matcher offsetTag = Pattern.compile("\\[offset:([+-]?\\d{1,9})\\]", Pattern.CASE_INSENSITIVE)
            .matcher(text);
        long offset = offsetTag.find() ? Long.parseLong(offsetTag.group(1)) : 0;
        Map<Long, LyricItemObj> lines = new HashMap<>();
        for (String line : text.split("\\r?\\n")) {
            Matcher matches = stamp.matcher(line);
            String words = stamp.matcher(line)
                .replaceAll("")
                .trim();
            while (matches.find()) {
                String fraction = matches.group(3);
                long ms = fraction == null ? 0 : Integer.parseInt((fraction + "00").substring(0, 3));
                long time = Math.max(
                    0,
                    Long.parseLong(matches.group(1)) * 60000 + Long.parseLong(matches.group(2)) * 1000 + ms + offset);
                time = time / 10 * 10;
                mergeLyricLine(lines, time, words);
            }
        }
        save.setLyric(lines);
        save.setHaveLyric(!lines.isEmpty());
        return save;
    }

    private static void mergeLyricLine(Map<Long, LyricItemObj> lines, long time, String words) {
        LyricItemObj existing = lines.get(time);
        if (existing == null) {
            lines.put(time, new LyricItemObj(words, "", time));
            return;
        }
        if (words.isEmpty() || words.equals(existing.lyric) || words.equals(existing.tlyric)) return;
        if (existing.lyric.isEmpty()) {
            existing.lyric = words;
            return;
        }

        // Some LRC files store translation first and romanized/original text second at the same timestamp.
        if (isCjkDominant(existing.lyric) && !isCjkDominant(words)) {
            existing.tlyric = existing.lyric;
            existing.lyric = words;
        } else if (existing.tlyric.isEmpty()) {
            existing.tlyric = words;
        } else {
            existing.tlyric += "\n" + words;
        }
    }

    private static boolean isCjkDominant(String text) {
        int cjk = 0;
        int other = 0;
        for (int index = 0; index < text.length();) {
            int codePoint = text.codePointAt(index);
            index += Character.charCount(codePoint);
            if (!Character.isLetter(codePoint)) continue;
            Character.UnicodeScript script = Character.UnicodeScript.of(codePoint);
            if (script == Character.UnicodeScript.HAN || script == Character.UnicodeScript.HIRAGANA
                || script == Character.UnicodeScript.KATAKANA
                || script == Character.UnicodeScript.HANGUL) {
                cjk++;
            } else {
                other++;
            }
        }
        return cjk > other;
    }

    public static final class Song extends SongInfoObj {

        public final LyricSave lyrics;

        public Song(String id, String api, String title, String player, long duration, String url, String cover,
            LyricSave lyrics) {
            super("", title, id, "", player, "", false, duration, cover, false, null, api);
            this.playerUrl = url;
            setDisplayId(title);
            this.lyrics = lyrics == null ? new LyricSave() : lyrics;
        }
    }
}
