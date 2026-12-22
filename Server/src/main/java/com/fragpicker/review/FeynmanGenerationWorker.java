package com.fragpicker.review;

import com.fragpicker.integration.chat.ChatModelProperties;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

@Service
@Profile("database")
@ConditionalOnProperty(name="fragpicker.feynman.generation.enabled",havingValue="true")
public class FeynmanGenerationWorker {
    private final FeynmanGenerationExecutor executor;private final FeynmanGenerationResponseStore responses;
    public FeynmanGenerationWorker(FeynmanGenerationExecutor executor,FeynmanGenerationResponseStore responses,ChatModelProperties chat,FeynmanGenerationSettings settings){
        if(!chat.enabled())throw new IllegalStateException("FEYNMAN_GENERATION_ENABLED requires AI_CHAT_ENABLED=true");
        chat.validateEnabled();this.executor=executor;this.responses=responses;
    }
    @Scheduled(fixedDelayString="${fragpicker.feynman.generation.poll-delay:10s}",initialDelayString="${fragpicker.feynman.generation.poll-delay:10s}")
    public void runOnce(){responses.reconcileInterrupted();executor.runOnce();}
}
