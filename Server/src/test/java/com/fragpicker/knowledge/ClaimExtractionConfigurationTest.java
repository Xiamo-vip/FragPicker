package com.fragpicker.knowledge;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fragpicker.integration.chat.ChatModelProperties;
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

class ClaimExtractionConfigurationTest {
    private void verifyFeature(boolean enabled){
        var lease=new EnrichmentLease(1,2,3,1,"fixture-owner",1);var store=mock(EnrichmentStore.class);var model=mock(ChatModel.class);var usage=mock(UsageGateway.class);
        when(store.claim()).thenReturn(Optional.of(lease));when(store.source(lease)).thenReturn(new KnowledgeSource("检索",null,null,"摘要","[]"));
        when(store.evidence(lease)).thenReturn(List.of(new KnowledgeSample("TRANSCRIPT",0,100,200,"数据量较小时可以顺序扫描。")));
        when(model.chat(any(ChatRequest.class))).thenReturn(ChatResponse.builder().aiMessage(AiMessage.from("""
            {"summary":"选择检索策略","points":["考虑数据量"],"categories":["TECHNOLOGY"],"displayTitle":"检索策略","introduction":"理解适用条件",
             "claims":[{"topic":"检索","conclusion":"可以顺序扫描","conditions":["数据量较小时"],"examples":[],"sourceKind":"TRANSCRIPT","sourceOrdinal":0,"quote":"数据量较小时可以顺序扫描。"}]}
            """)).build());
        when(usage.chat(any(EnrichmentLease.class),any(ChatRequest.class))).thenAnswer(c->model.chat((ChatRequest)c.getArgument(1)));
        var runner=new ApplicationContextRunner().withUserConfiguration(EnrichmentConfiguration.class)
            .withPropertyValues("spring.profiles.active=database","fragpicker.knowledge.enrichment.enabled=true","fragpicker.knowledge.enrichment.poll-delay=30s")
            .withBean(EnrichmentStore.class,()->store).withBean(ChatModel.class,()->model).withBean(UsageGateway.class,()->usage)
            .withBean(ObjectMapper.class,ObjectMapper::new).withBean(EnrichmentProperties.class,()->new EnrichmentProperties(true,Duration.ofSeconds(30),Duration.ofMinutes(5),3,Duration.ofSeconds(10)))
            .withBean(ChatModelProperties.class,()->new ChatModelProperties(true,"https://fixture.invalid","fixture-only","test-model",Duration.ofSeconds(60),4096));
        if(enabled)runner=runner.withPropertyValues("fragpicker.knowledge.claims.extract-with-enrichment=true");
        runner.run(c->{assertThat(c).hasNotFailed();assertThat(c.getBean(EnrichmentWorker.class).runOnce()).isTrue();var result=org.mockito.ArgumentCaptor.forClass(EnrichmentResult.class);
            verify(store).complete(eq(lease),result.capture(),eq("test-model"),anyList());
            if(enabled)assertThat(result.getValue().claimExtraction().items()).hasSize(1);else assertThat(result.getValue().claimExtraction()).isNull();
            verify(model,times(1)).chat(any(ChatRequest.class));verify(usage,times(1)).chat(eq(lease),any(ChatRequest.class));
        });
    }
    @Test void defaultDoesNotExtractOrPersistClaims(){verifyFeature(false);}
    @Test void explicitOptInUsesExistingMeteredCall(){verifyFeature(true);}
}
