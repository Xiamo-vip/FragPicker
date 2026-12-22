package com.fragpicker.review;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("fragpicker.review.generation")
public record ReviewGenerationSettings(boolean enabled,Duration pollDelay) {
    public ReviewGenerationSettings {
        if(pollDelay==null)pollDelay=Duration.ofSeconds(10);
        if(pollDelay.compareTo(Duration.ofSeconds(1))<0 || pollDelay.compareTo(Duration.ofHours(1))>0)
            throw new IllegalArgumentException("REVIEW_GENERATION_POLL_DELAY must be between 1s and 1h");
    }
}
