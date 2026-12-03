package com.Lilith.FMusic.server.core.utils;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

import com.Lilith.FMusic.codec.PlayHeaders;
import com.Lilith.FMusic.server.core.objs.music.HeaderRuleObj;

/**
 * 依据播放链接的主机名匹配并合并请求头规则。
 */
public final class UrlHeaderMatcher {

    private static final HeaderRuleObj BILIBILI = HeaderRuleObj.forHostSuffixes(
        Arrays.asList("bilivideo.com", "bilivideo.cn", "hdslb.com", "bilibili.com"),
        Collections.emptyList(),
        bilibiliHeaders());

    private static Map<String, String> bilibiliHeaders() {
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("Referer", "https://www.bilibili.com/");
        headers.put("Origin", "https://www.bilibili.com");
        return headers;
    }

    public static Map<String, String> publicDefaults(String url, Map<String, String> headers) {
        Map<String, String> combined = new LinkedHashMap<>(match(url, Collections.singletonList(BILIBILI)));
        combined.putAll(PlayHeaders.sanitize(headers));
        return PlayHeaders.sanitize(combined);
    }

    private UrlHeaderMatcher() {}

    /**
     * 按规则列表匹配播放链接所需的 HTTP 请求头。
     *
     * @param url   播放地址
     * @param rules 请求头规则列表
     * @return 规范化后的不可变请求头映射
     */
    public static Map<String, String> match(String url, Collection<HeaderRuleObj> rules) {
        if (url == null || rules == null || rules.isEmpty()) {
            return Collections.emptyMap();
        }
        String host = extractHost(url);
        if (host == null) {
            return Collections.emptyMap();
        }

        Map<String, String> merged = new LinkedHashMap<>();
        for (HeaderRuleObj rule : rules) {
            if (rule == null || rule.getHeaders()
                .isEmpty()) {
                continue;
            }
            if (isExcluded(host, rule.getExcludedHostContains())) {
                continue;
            }
            if (matchesHost(host, rule)) {
                merged.putAll(rule.getHeaders());
            }
        }
        return PlayHeaders.sanitize(merged);
    }

    /**
     * 规范化并过滤请求头映射。
     *
     * @param raw 原始请求头映射
     * @return 规范化后的不可变请求头映射
     */
    public static Map<String, String> sanitizeHeaders(Map<String, String> raw) {
        return PlayHeaders.sanitize(raw);
    }

    private static boolean isExcluded(String host, Collection<String> excludedContains) {
        for (String token : excludedContains) {
            if (host.contains(token)) {
                return true;
            }
        }
        return false;
    }

    private static boolean matchesHost(String host, HeaderRuleObj rule) {
        if (rule.getExactHosts()
            .contains(host)) {
            return true;
        }
        for (String suffix : rule.getHostSuffixes()) {
            if (host.equals(suffix) || host.endsWith("." + suffix)) {
                return true;
            }
        }
        return false;
    }

    private static String extractHost(String url) {
        String trimmed = url.trim();
        if (trimmed.isEmpty()) {
            return null;
        }
        try {
            URI uri = new URI(trimmed);
            if (!"http".equalsIgnoreCase(uri.getScheme()) && !"https".equalsIgnoreCase(uri.getScheme())
                || uri.getRawUserInfo() != null) return null;
            String host = uri.getHost();
            if (host == null) {
                return null;
            }
            String lower = host.toLowerCase(Locale.ROOT);
            while (lower.endsWith(".")) {
                lower = lower.substring(0, lower.length() - 1);
            }
            return lower.isEmpty() ? null : lower;
        } catch (URISyntaxException e) {
            return null;
        }
    }
}
