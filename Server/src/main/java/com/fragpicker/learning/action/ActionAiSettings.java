package com.fragpicker.learning.action;


import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("fragpicker.actions.ai")
public record ActionAiSettings(boolean enabled,Duration pollDelay){
    public ActionAiSettings{
        if(pollDelay==null)pollDelay=Duration.ofSeconds(10);
        if(pollDelay.compareTo(Duration.ofSeconds(1))<0 || pollDelay.compareTo(Duration.ofHours(1))>0)
            throw new IllegalArgumentException("ACTION_AI_POLL_DELAY must be between 1s and 1h");
    }
}
