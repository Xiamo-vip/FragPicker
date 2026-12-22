package com.fragpicker.review;

import com.fragpicker.integration.chat.ChatModelProperties;
import com.fragpicker.usage.UsageLedgerService;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

@Service
@Profile("database")
@ConditionalOnProperty(name="fragpicker.review.generation.enabled",havingValue="true")
public class ReviewGenerationWorker {
    private final ReviewGenerationExecutor executor;
    private final ReviewGenerationMapper jobs;
    private final UsageLedgerService usage;
    public ReviewGenerationWorker(ReviewGenerationExecutor executor,ReviewGenerationMapper jobs,UsageLedgerService usage,ChatModelProperties chat,ReviewGenerationSettings settings){
        if(!chat.enabled())throw new IllegalStateException("REVIEW_GENERATION_ENABLED requires AI_CHAT_ENABLED=true");
        chat.validateEnabled();this.executor=executor;this.jobs=jobs;this.usage=usage;
    }
    @Scheduled(fixedDelayString="${fragpicker.review.generation.poll-delay:10s}",initialDelayString="${fragpicker.review.generation.poll-delay:10s}")
    public void runOnce(){
        // Each settlement has its own owner-lock transaction. Never settle while holding queue locks.
        for(var receipt:jobs.interruptedUsage())usage.finishReview(receipt.userId(),receipt.id(),null,null,0,"REVIEW_CALL_INTERRUPTED");
        executor.runOnce();
    }
}
