package com.fragpicker.knowledge.search;

import java.net.URI;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("fragpicker.knowledge.search.rerank")
public record RerankProperties(boolean enabled, URI endpoint, String token, Duration timeout, int candidates) {
    void validate() {
        if (!enabled || endpoint == null || !localHost(endpoint.getHost()) || endpoint.getUserInfo() != null
                || endpoint.getQuery() != null || endpoint.getFragment() != null
                || endpoint.getPort() == 0 || endpoint.getPort() > 65535
                || !("http".equals(endpoint.getScheme()) || "https".equals(endpoint.getScheme()))
                || !(endpoint.getPath().isEmpty() || endpoint.getPath().equals("/"))
                || token == null || !token.matches("[!-~]{1,512}") || candidates < 1 || candidates > 16
                || timeout == null || timeout.compareTo(Duration.ofMillis(100)) < 0
                || timeout.compareTo(Duration.ofSeconds(5)) > 0)
            throw new IllegalStateException("Invalid local reranker configuration");
    }
    private static boolean localHost(String host) {
        if (host == null) return false;
        if (host.equals("localhost") || host.equals("media-worker") || host.equals("[::1]")) return true;
        if (!host.matches("[0-9]+\\.[0-9]+\\.[0-9]+\\.[0-9]+")) return false;
        var parts = host.split("\\.");
        int[] octets = new int[4];
        for (int i = 0; i < 4; i++) {
            if (parts[i].length() > 3 || (parts[i].length() > 1 && parts[i].startsWith("0"))) return false;
            octets[i] = Integer.parseInt(parts[i]);
            if (octets[i] > 255) return false;
        }
        return octets[0] == 127 || octets[0] == 10 || (octets[0] == 192 && octets[1] == 168)
                || (octets[0] == 172 && octets[1] >= 16 && octets[1] <= 31);
    }
    @Override public String toString() { return "RerankProperties[enabled=" + enabled + ", candidates=" + candidates + "]"; }
}
