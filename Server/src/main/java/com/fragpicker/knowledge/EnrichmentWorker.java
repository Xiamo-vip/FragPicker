package com.fragpicker.knowledge;

import org.slf4j.*;
import org.springframework.scheduling.annotation.Scheduled;

public class EnrichmentWorker {
    private static final Logger log = LoggerFactory.getLogger(EnrichmentWorker.class);
    private final EnrichmentStore store;
    private final KnowledgeEnricher enricher;
    private final String model;
    private final com.fragpicker.usage.UsageGateway usage;
    public EnrichmentWorker(EnrichmentStore store, KnowledgeEnricher enricher, String model) { this(store,enricher,model,null); }
    public EnrichmentWorker(EnrichmentStore store,KnowledgeEnricher enricher,String model,com.fragpicker.usage.UsageGateway usage) {
        this.store=store;this.enricher=enricher;this.model=model;this.usage=usage;
    }
    @Scheduled(fixedDelayString = "${fragpicker.knowledge.enrichment.poll-delay}", initialDelayString = "${fragpicker.knowledge.enrichment.poll-delay}")
    public void poll() {
        try { runOnce(); } catch (Exception failure) { log.warn("Knowledge poll failed ({})", failure.getClass().getSimpleName()); }
    }
    public boolean runOnce() {
        var claimed = store.claim(); if (claimed.isEmpty()) return false; var lease = claimed.get();
        try {
            var samples=store.evidence(lease);
            var source=store.source(lease);
            if(enricher.comparesClaims()){
                var prior=store.priorClaims(lease,source);
                var result=enricher.enrichComparing(source,samples,prior,usage==null?enricherModel():request->usage.chat(lease,request));
                store.complete(lease,result,model,samples,prior);
                return true;
            }
            var result=usage==null?enricher.enrichEvidence(source,samples):enricher.enrichEvidence(source,samples,
                request->usage.chat(lease,request));
            store.complete(lease,result,model,samples);
        }
        catch (com.fragpicker.usage.UsageAdmissionFailure waiting) { store.defer(lease,waiting.code(),waiting.retryAt()); }
        catch (EnrichmentFailure failure) { store.fail(lease, failure.code(), failure.retryable()); }
        catch (Exception failure) {
            log.warn("Knowledge job {} failed internally ({})", lease.jobId(), failure.getClass().getSimpleName());
            store.fail(lease, "KNOWLEDGE_INTERNAL_ERROR", true);
        }
        return true;
    }
    private java.util.function.Function<dev.langchain4j.model.chat.request.ChatRequest,dev.langchain4j.model.chat.response.ChatResponse> enricherModel(){return enricher::chat;}
}
