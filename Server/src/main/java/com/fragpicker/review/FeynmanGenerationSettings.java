package com.fragpicker.review;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("fragpicker.feynman.generation")
public record FeynmanGenerationSettings(boolean enabled,Duration pollDelay){
    public FeynmanGenerationSettings{
        if(pollDelay==null)pollDelay=Duration.ofSeconds(10);
        if(pollDelay.compareTo(Duration.ofSeconds(1))<0 || pollDelay.compareTo(Duration.ofHours(1))>0)
            throw new IllegalArgumentException("FEYNMAN_GENERATION_POLL_DELAY must be between 1s and 1h");
    }
}
