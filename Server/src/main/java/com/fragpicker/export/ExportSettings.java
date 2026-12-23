package com.fragpicker.export;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

@ConfigurationProperties("fragpicker.exports")
public record ExportSettings(@DefaultValue("true") boolean enabled,@DefaultValue("5s") Duration pollDelay,
 @DefaultValue("5m") Duration leaseDuration,@DefaultValue("24h") Duration retention,
 @DefaultValue("1000") int maxVideos,@DefaultValue("100000") int maxRows,
 @DefaultValue("16777216") int maxSnapshotBytes,@DefaultValue("33554432") int maxArtifactBytes) {
 public ExportSettings {
  if(pollDelay==null || pollDelay.compareTo(Duration.ofSeconds(1))<0 || pollDelay.compareTo(Duration.ofHours(1))>0 || leaseDuration==null || leaseDuration.compareTo(Duration.ofSeconds(15))<0 || leaseDuration.compareTo(Duration.ofMinutes(30))>0 || retention==null || retention.compareTo(Duration.ofMinutes(1))<0 || retention.compareTo(Duration.ofDays(7))>0 || maxVideos<1 || maxVideos>5000 || maxRows<1 || maxRows>200000 || maxSnapshotBytes<1024 || maxSnapshotBytes>32*1024*1024 || maxArtifactBytes<1024 || maxArtifactBytes>48*1024*1024)throw new IllegalArgumentException("Invalid export resource limits");
 }
}
