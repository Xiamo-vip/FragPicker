package com.fragpicker.knowledge;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fragpicker.integration.chat.ChatModelProperties;
import com.fragpicker.knowledge.claim.ClaimComparison;
import com.fragpicker.usage.UsageGateway;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import java.time.Duration;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class ClaimComparisonConfigurationTest {
    private ApplicationContextRunner runner(EnrichmentStore store,ChatModel model,UsageGateway usage){return new ApplicationContextRunner().withUserConfiguration(EnrichmentConfiguration.class)
        .withPropertyValues("spring.profiles.active=database","fragpicker.knowledge.enrichment.enabled=true","fragpicker.knowledge.enrichment.poll-delay=30s")
        .withBean(EnrichmentStore.class,()->store).withBean(ChatModel.class,()->model).withBean(UsageGateway.class,()->usage).withBean(ObjectMapper.class,ObjectMapper::new)
        .withBean(EnrichmentProperties.class,()->new EnrichmentProperties(true,Duration.ofSeconds(30),Duration.ofMinutes(5),3,Duration.ofSeconds(10)))
        .withBean(ChatModelProperties.class,()->new ChatModelProperties(true,"https://fixture.invalid","fixture-only","test-model",Duration.ofSeconds(60),4096));}
    private void check(boolean enabled){
        var store=mock(EnrichmentStore.class);var model=mock(ChatModel.class);var usage=mock(UsageGateway.class);var lease=new EnrichmentLease(1,2,3,1,"owner",1);
        var source=new KnowledgeSource("检索",null,null,"摘要","[]");var prior=new ClaimComparison.Context(List.of(),"EMPTY");when(store.claim()).thenReturn(Optional.of(lease));when(store.source(lease)).thenReturn(source);when(store.evidence(lease)).thenReturn(List.of());when(store.priorClaims(lease,source)).thenReturn(prior);
        when(model.chat(any(ChatRequest.class))).thenReturn(ChatResponse.builder().aiMessage(AiMessage.from("{\"summary\":\"摘要\",\"points\":[\"要点\"],\"categories\":[\"LEARNING\"],\"displayTitle\":\"标题\",\"introduction\":\"简介\",\"claims\":[],\"claimRelations\":[]}")).build());
        when(usage.chat(any(EnrichmentLease.class),any(ChatRequest.class))).thenAnswer(c->model.chat((ChatRequest)c.getArgument(1)));
        var context=runner(store,model,usage).withPropertyValues("fragpicker.knowledge.claims.extract-with-enrichment=true");if(enabled)context=context.withPropertyValues("fragpicker.knowledge.claims.compare-with-enrichment=true");
        context.run(c->{assertThat(c).hasNotFailed();assertThat(c.getBean(EnrichmentWorker.class).runOnce()).isTrue();var capture=org.mockito.ArgumentCaptor.forClass(EnrichmentResult.class);
            if(enabled){verify(store).priorClaims(lease,source);verify(store).complete(eq(lease),capture.capture(),eq("test-model"),anyList(),eq(prior));assertThat(capture.getValue().claimExtraction().relations()).isEmpty();}
            else{verify(store,never()).priorClaims(any(),any());verify(store).complete(eq(lease),capture.capture(),eq("test-model"),anyList());assertThat(capture.getValue().claimExtraction().relations()).isNull();}
            verify(usage,times(1)).chat(eq(lease),any(ChatRequest.class));verify(model,times(1)).chat(any(ChatRequest.class));
        });
    }
    @Test void defaultDoesNotLookupOrCompareHistoricalClaims(){check(false);}
    @Test void enabledComparisonUsesExistingWorkerAndOneMeteredCall(){check(true);}
    @Test void comparisonWithoutExtractionFailsConfiguration(){runner(mock(EnrichmentStore.class),mock(ChatModel.class),mock(UsageGateway.class))
        .withPropertyValues("fragpicker.knowledge.claims.compare-with-enrichment=true").run(c->assertThat(c).hasFailed());}
}
