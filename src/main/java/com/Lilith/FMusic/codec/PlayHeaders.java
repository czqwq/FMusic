package com.Lilith.FMusic.codec;

import java.net.URI;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/** Public HTTP metadata only. Login headers must never be broadcast to players. */
public final class PlayHeaders {

    static final int MAX_VALUE = 1024;
    static final int MAX_HEADERS = 5;

    private PlayHeaders() {}

    public static Map<String, String> sanitize(Map<String, String> raw) {
        if (raw == null || raw.isEmpty()) return Collections.emptyMap();
        Map<String, String> safe = new LinkedHashMap<>();
        for (Map.Entry<String, String> entry : raw.entrySet()) {
            if (entry.getKey() == null || entry.getValue() == null) continue;
            String key = entry.getKey()
                .toLowerCase(Locale.ROOT);
            String name;
            switch (key) {
                case "referer":
                    name = "Referer";
                    break;
                case "origin":
                    name = "Origin";
                    break;
                case "user-agent":
                    name = "User-Agent";
                    break;
                case "accept":
                    name = "Accept";
                    break;
                case "accept-language":
                    name = "Accept-Language";
                    break;
                default:
                    continue;
            }
            String value = entry.getValue();
            if (value.isEmpty() || value.length() > MAX_VALUE
                || !value.chars()
                    .allMatch(c -> c >= 32 && c <= 126)) {
                continue;
            }
            if (("referer".equals(key) || "origin".equals(key)) && !isPublicSource(value, "origin".equals(key))) {
                continue;
            }
            safe.put(name, value);
        }
        return Collections.unmodifiableMap(safe);
    }

    private static boolean isPublicSource(String value, boolean origin) {
        try {
            URI uri = URI.create(value);
            return uri.getHost() != null && uri.getRawUserInfo() == null
                && uri.getRawQuery() == null
                && uri.getRawFragment() == null
                && ("https".equalsIgnoreCase(uri.getScheme()) || "http".equalsIgnoreCase(uri.getScheme()))
                && (!origin || uri.getRawPath()
                    .isEmpty() || "/".equals(uri.getRawPath()));
        } catch (IllegalArgumentException e) {
            return false;
        }
    }
}
