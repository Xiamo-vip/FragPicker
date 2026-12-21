package com.fragpicker.knowledge;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fragpicker.integration.chat.ChatModelProperties;
import dev.langchain4j.model.chat.ChatModel;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.*;
import org.springframework.scheduling.annotation.EnableScheduling;

@Configuration(proxyBeanMethods = false)
@Profile("database")
@EnableScheduling
@ConditionalOnProperty(prefix = "fragpicker.knowledge.enrichment", name = "enabled", havingValue = "true")
public class EnrichmentConfiguration {
    @Bean(name="enrichmentWorker")
    EnrichmentWorker meteredEnrichmentWorker(EnrichmentStore store,ChatModel model,ObjectMapper json,EnrichmentProperties worker,ChatModelProperties chat,
            @org.springframework.beans.factory.annotation.Value("${fragpicker.knowledge.concepts.extract-with-enrichment:false}") boolean extractConcepts,
            com.fragpicker.usage.UsageGateway usage,
            @org.springframework.beans.factory.annotation.Value("${fragpicker.knowledge.claims.extract-with-enrichment:false}")boolean extractClaims,
            @org.springframework.beans.factory.annotation.Value("${fragpicker.knowledge.claims.compare-with-enrichment:false}")boolean compareClaims) {
        validate(worker,chat);
        return new EnrichmentWorker(store,new KnowledgeEnricher(model,json,extractConcepts,extractClaims,compareClaims),chat.model(),usage);
    }
    // Preserve the standalone constructor/helper used by existing functional tests.
    EnrichmentWorker enrichmentWorker(EnrichmentStore store, ChatModel model, ObjectMapper json, EnrichmentProperties worker, ChatModelProperties chat,
            boolean extractConcepts) {
        validate(worker,chat);
        return new EnrichmentWorker(store,new KnowledgeEnricher(model,json,extractConcepts),chat.model());
    }
    private void validate(EnrichmentProperties worker,ChatModelProperties chat) {
        worker.validate(); chat.validateEnabled();
        if (!chat.enabled()) throw new IllegalStateException("KNOWLEDGE_ENRICHMENT_ENABLED requires AI_CHAT_ENABLED");
        if (chat.model().length() > 128) throw new IllegalStateException("AI_CHAT_MODEL must fit enrichment metadata (128 characters)");
        if (worker.leaseDuration().compareTo(chat.timeout().plusSeconds(15)) < 0) throw new IllegalStateException("KNOWLEDGE_LEASE_DURATION must cover the chat timeout");
    }
}
