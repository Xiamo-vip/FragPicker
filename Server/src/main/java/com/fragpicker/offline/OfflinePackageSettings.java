package com.fragpicker.offline;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

@ConfigurationProperties("fragpicker.offline-packages")
public record OfflinePackageSettings(@DefaultValue("true") boolean enabled,@DefaultValue("5s") Duration pollDelay,
    @DefaultValue("5m") Duration leaseDuration,@DefaultValue("7d") Duration retention,@DefaultValue("200") int maxVideos,
    @DefaultValue("2048") int maxResources,@DefaultValue("16777216") int maxAssetBytes,@DefaultValue("67108864") int maxPackageBytes,
    @DefaultValue("5") int maxRetained){
    public OfflinePackageSettings {
        if(pollDelay==null || pollDelay.compareTo(Duration.ofSeconds(1))<0 || pollDelay.compareTo(Duration.ofHours(1))>0
            || leaseDuration==null || leaseDuration.compareTo(Duration.ofSeconds(15))<0 || leaseDuration.compareTo(Duration.ofMinutes(30))>0
            || retention==null || retention.compareTo(Duration.ofMinutes(1))<0 || retention.compareTo(Duration.ofDays(30))>0
            || maxVideos<1 || maxVideos>1000 || maxResources<1 || maxResources>4096 || maxAssetBytes<1024 || maxAssetBytes>16*1024*1024
            || maxPackageBytes<maxAssetBytes || maxPackageBytes>128*1024*1024 || maxRetained<1 || maxRetained>20)throw new IllegalArgumentException("Invalid offline package limits");
    }
}
