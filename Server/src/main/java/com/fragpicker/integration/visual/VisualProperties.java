package com.fragpicker.integration.visual;

import java.net.URI;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("fragpicker.integrations.visual")
public record VisualProperties(boolean enabled, URI endpoint, String token, int frameLimit,
                               boolean ocr, Duration timeout, boolean semantic, int captionLimit) {
    @org.springframework.boot.context.properties.bind.ConstructorBinding
    public VisualProperties {}

    public VisualProperties(boolean enabled, URI endpoint, String token, int frameLimit, boolean ocr, Duration timeout) {
        this(enabled, endpoint, token, frameLimit, ocr, timeout, false, 0);
    }

    void validate() {
        if (!enabled || endpoint == null || endpoint.getHost() == null || endpoint.getUserInfo() != null
                || endpoint.getQuery() != null || endpoint.getFragment() != null
                || !("http".equals(endpoint.getScheme()) || "https".equals(endpoint.getScheme()))
                || !("/".equals(endpoint.getPath()) || endpoint.getPath().isEmpty())
                || token == null || !token.matches("[!-~]{1,512}")
                || captionLimit < 0 || captionLimit > 8
                || frameLimit < 1 || frameLimit > 60 || timeout == null
                || timeout.compareTo(Duration.ofSeconds(1)) < 0 || timeout.compareTo(Duration.ofMinutes(30)) > 0) {
            throw new IllegalStateException("Invalid visual worker configuration");
        }
    }

    @Override public String toString() {
        return "VisualProperties[enabled=" + enabled + ", frameLimit=" + frameLimit + ", ocr=" + ocr + "]";
    }
}
