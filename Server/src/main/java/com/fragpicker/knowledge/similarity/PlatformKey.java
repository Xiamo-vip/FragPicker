package com.fragpicker.knowledge.similarity;

import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.Optional;
import java.util.regex.Pattern;

/** Direct links only. A shared platform identifier does not imply byte identity. */
public record PlatformKey(String platform, String resourceKey) {
    private static final Pattern BILI = Pattern.compile("/video/(BV[A-Za-z0-9]{10}|av[1-9][0-9]{0,19})/?");
    private static final Pattern DOUYIN = Pattern.compile("/video/([1-9][0-9]{5,21})/?");
    private static final Pattern SHARE = Pattern.compile("/share/video/([1-9][0-9]{5,21})/?");
    private static final Pattern NOTE = Pattern.compile("/(?:explore|discovery/item)/([a-fA-F0-9]{24})/?");

    public static Optional<PlatformKey> from(URI source) {
        var path = source.getRawPath();
        return switch (source.getHost()) {
            case "www.bilibili.com", "m.bilibili.com" -> {
                var m = BILI.matcher(path);
                if (!m.matches()) yield Optional.empty();
                String part = null;
                for (String field : source.getRawQuery() == null ? new String[0] : source.getRawQuery().split("&")) {
                    var kv = field.split("=", 2);
                    if (!URLDecoder.decode(kv[0], StandardCharsets.UTF_8).equals("p")) continue;
                    if (part != null || kv.length != 2 || !kv[1].matches("[1-9][0-9]{0,5}")) yield Optional.empty();
                    part = kv[1];
                }
                yield Optional.of(new PlatformKey("BILIBILI", m.group(1) + ":" + (part == null ? "1" : part)));
            }
            case "www.douyin.com" -> match(DOUYIN, path, "DOUYIN");
            case "www.iesdouyin.com" -> match(SHARE, path, "DOUYIN");
            case "www.xiaohongshu.com" -> match(NOTE, path, "XHS");
            default -> Optional.empty();
        };
    }

    private static Optional<PlatformKey> match(Pattern pattern, String path, String platform) {
        var matcher = pattern.matcher(path);
        return matcher.matches() ? Optional.of(new PlatformKey(platform, matcher.group(1))) : Optional.empty();
    }

    @Override public String toString() { return "PlatformKey[redacted]"; }
}
