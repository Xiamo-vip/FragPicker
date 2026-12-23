package com.fragpicker.learning.action;


import com.fragpicker.integration.chat.ChatModelProperties;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

@Service
@Profile("database")
@ConditionalOnProperty(name="fragpicker.actions.ai.enabled",havingValue="true")
public class ActionAiWorker {
    private final ActionAiExecutor executor;private final ActionAiResponseStore responses;
    public ActionAiWorker(ActionAiExecutor executor,ActionAiResponseStore responses,ChatModelProperties chat,ActionAiSettings settings){
        if(!chat.enabled())throw new IllegalStateException("ACTION_AI_ENABLED requires AI_CHAT_ENABLED=true");
        chat.validateEnabled();this.executor=executor;this.responses=responses;
    }
    @Scheduled(fixedDelayString="${fragpicker.actions.ai.poll-delay:10s}",initialDelayString="${fragpicker.actions.ai.poll-delay:10s}")
    public void runOnce(){responses.reconcileInterrupted();executor.runOnce();}
}
