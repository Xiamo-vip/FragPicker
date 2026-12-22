package com.fragpicker.knowledge.claim.compare;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("fragpicker.knowledge.claims.manual")
public record ComparisonProperties(boolean enabled,Duration pollDelay,Duration leaseDuration,int localRetries) {
    public void validate(){if(pollDelay==null || pollDelay.compareTo(Duration.ofMillis(100))<0 || leaseDuration==null
        || leaseDuration.compareTo(Duration.ofSeconds(30))<0 || leaseDuration.compareTo(Duration.ofHours(1))>0 || localRetries<1 || localRetries>10)throw new IllegalStateException("Invalid manual comparison worker configuration");}
}
