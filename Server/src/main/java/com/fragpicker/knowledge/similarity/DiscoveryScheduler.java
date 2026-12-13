package com.fragpicker.knowledge.similarity;

import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.*;
import org.springframework.scheduling.annotation.*;

@Configuration(proxyBeanMethods = false)
@Profile("database")
@EnableScheduling
@ConditionalOnProperty(prefix="fragpicker.knowledge.discovery", name="enabled", havingValue="true")
public class DiscoveryScheduler {
    private final DiscoveryService service;
    public DiscoveryScheduler(DiscoveryService service) { this.service = service; }

    @Scheduled(fixedDelayString="${fragpicker.knowledge.discovery.poll-delay:500ms}")
    public void poll() {
        try { service.runOnce(); }
        catch (RuntimeException failure) {
            LoggerFactory.getLogger(DiscoveryScheduler.class).warn("Discovery poll failed: {}", failure.getClass().getSimpleName());
        }
    }
}
