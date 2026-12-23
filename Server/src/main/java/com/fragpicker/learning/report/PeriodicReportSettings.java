package com.fragpicker.learning.report;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

@ConfigurationProperties("fragpicker.reports")
public record PeriodicReportSettings(@DefaultValue("true")boolean enabled,@DefaultValue("30s")Duration pollDelay,
    @DefaultValue("2m")Duration leaseDuration,@DefaultValue("5m")Duration checkDelay,
    @DefaultValue("5m")Duration accountScanDelay,@DefaultValue("1")int batchSize){
    public PeriodicReportSettings{
        range(pollDelay,Duration.ofSeconds(1),Duration.ofHours(1));range(leaseDuration,Duration.ofSeconds(15),Duration.ofMinutes(30));
        range(checkDelay,Duration.ofSeconds(1),Duration.ofDays(1));range(accountScanDelay,Duration.ofSeconds(1),Duration.ofDays(1));
        if(batchSize<1 || batchSize>5)throw new IllegalArgumentException("REPORT_BATCH_SIZE must be between1 and5");
    }
    private static void range(Duration value,Duration min,Duration max){if(value==null || value.compareTo(min)<0 || value.compareTo(max)>0)throw new IllegalArgumentException("Invalid periodic report duration");}
}
