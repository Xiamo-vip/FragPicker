package com.fragpicker.knowledge.similarity;

import com.fragpicker.knowledge.index.IndexStore.FirstIndex;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

/** Queue metadata only. Never compare media inside the indexing transaction. */
@Component
@Profile("database")
@ConditionalOnProperty(prefix="fragpicker.knowledge.discovery", name="on-first-index", havingValue="true")
public class IndexDiscoveryListener {
    private final DiscoveryMapper jobs;
    public IndexDiscoveryListener(DiscoveryMapper jobs) { this.jobs = jobs; }

    @TransactionalEventListener(phase=TransactionPhase.BEFORE_COMMIT)
    public void enqueue(FirstIndex event) {
        // IndexStore already locks the owner and fragment. Respect existing manual runs and cancellation.
        long owner = event.owner(), id = event.fragmentId();
        if (jobs.lock(owner, id) == null)
            jobs.create(owner, id, 1, ContentComparison.VERSION, jobs.bounds(owner, id));
    }
}
