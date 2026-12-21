package com.fragpicker.knowledge;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fragpicker.integration.chat.ChatModelProperties;
import dev.langchain4j.model.chat.ChatModel;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.scheduling.config.ScheduledTaskHolder;
import java.time.Duration;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class EnrichmentConfigurationTest {
    private EnrichmentProperties worker(Duration lease) { return new EnrichmentProperties(true, Duration.ofSeconds(30), lease, 3, Duration.ofSeconds(10)); }
    private ChatModelProperties chat(boolean enabled) { return new ChatModelProperties(enabled, "https://api.deepseek.com", "test-only-key", "test-model", Duration.ofSeconds(60), 4096); }
    @Test void onlySchedulesWhenEnabled() {
        for (boolean enabled : new boolean[]{true, false}) {
            new ApplicationContextRunner().withUserConfiguration(EnrichmentConfiguration.class)
                    .withPropertyValues("spring.profiles.active=database", "fragpicker.knowledge.enrichment.enabled=" + enabled, "fragpicker.knowledge.enrichment.poll-delay=30s")
                    .withBean(EnrichmentStore.class, () -> mock(EnrichmentStore.class)).withBean(ChatModel.class, () -> mock(ChatModel.class))
                    .withBean(ObjectMapper.class, ObjectMapper::new).withBean(EnrichmentProperties.class, () -> worker(Duration.ofMinutes(5)))
                    .withBean(ChatModelProperties.class, () -> chat(true))
                    .withBean(com.fragpicker.usage.UsageGateway.class,()->mock(com.fragpicker.usage.UsageGateway.class))
                    .run(ctx -> {
                        assertThat(ctx).hasNotFailed();
                        if (enabled) { assertThat(ctx).hasSingleBean(EnrichmentWorker.class); assertThat(ctx.getBean(ScheduledTaskHolder.class).getScheduledTasks()).hasSize(1); }
                        else assertThat(ctx).doesNotHaveBean(EnrichmentWorker.class);
                    });
        }
    }
    @Test void structuredExtractionRequiresExplicitOptInAndUsesOnlyTheExistingModelCall() {
        for (boolean optIn : new boolean[]{false,true}) {
            var store=mock(EnrichmentStore.class); var model=mock(ChatModel.class);
            var lease=new EnrichmentLease(1,2,3,1,"fixture-owner",1);
            when(store.claim()).thenReturn(java.util.Optional.of(lease));
            when(store.source(lease)).thenReturn(new KnowledgeSource("导数",null,null,"导数", "[]"));
            when(store.evidence(lease)).thenReturn(java.util.List.of(new KnowledgeSample("TRANSCRIPT",0,0,1000,"切线帮助理解导数。")));
            when(model.chat(org.mockito.ArgumentMatchers.any(dev.langchain4j.model.chat.request.ChatRequest.class)))
                .thenReturn(dev.langchain4j.model.chat.response.ChatResponse.builder().aiMessage(dev.langchain4j.data.message.AiMessage.from("""
                    {"summary":"理解导数。","points":["看切线。"],"categories":["LEARNING"],"displayTitle":"理解导数","introduction":"用切线理解导数。",
                     "concepts":[{"name":"切线","kind":"CONCEPT","quote":"切线帮助理解导数。"}]}
                    """)).build());
            var runner=new ApplicationContextRunner().withUserConfiguration(EnrichmentConfiguration.class)
                .withPropertyValues("spring.profiles.active=database","fragpicker.knowledge.enrichment.enabled=true","fragpicker.knowledge.enrichment.poll-delay=30s")
                .withBean(EnrichmentStore.class,()->store).withBean(ChatModel.class,()->model)
                .withBean(ObjectMapper.class,ObjectMapper::new).withBean(EnrichmentProperties.class,()->worker(Duration.ofMinutes(5)))
                .withBean(ChatModelProperties.class,()->chat(true))
                .withBean(com.fragpicker.usage.UsageGateway.class,()->{
                    var usage=mock(com.fragpicker.usage.UsageGateway.class);
                    when(usage.chat(org.mockito.ArgumentMatchers.any(EnrichmentLease.class),org.mockito.ArgumentMatchers.any()))
                        .thenAnswer(call->model.chat((dev.langchain4j.model.chat.request.ChatRequest)call.getArgument(1)));
                    return usage;
                });
            if(optIn)runner=runner.withPropertyValues("fragpicker.knowledge.concepts.extract-with-enrichment=true");
            runner.run(ctx->{
                assertThat(ctx).hasNotFailed(); assertThat(ctx.getBean(EnrichmentWorker.class).runOnce()).isTrue();
                var result=org.mockito.ArgumentCaptor.forClass(EnrichmentResult.class);
                verify(store).complete(org.mockito.ArgumentMatchers.eq(lease),result.capture(),org.mockito.ArgumentMatchers.eq("test-model"),org.mockito.ArgumentMatchers.anyList());
                assertThat(result.getValue().concepts()).hasSize(optIn?1:0);
                verify(model,times(1)).chat(org.mockito.ArgumentMatchers.any(dev.langchain4j.model.chat.request.ChatRequest.class));
                verify(ctx.getBean(com.fragpicker.usage.UsageGateway.class)).chat(org.mockito.ArgumentMatchers.eq(lease),org.mockito.ArgumentMatchers.any());
            });
        }
    }
    @Test void validatesWorkerBoundsDependenciesAndTimeoutBudget() {
        assertThatThrownBy(() -> new EnrichmentProperties(true, Duration.ZERO, Duration.ofMinutes(5), 3, Duration.ofSeconds(10)).validate()).hasMessageContaining("POLL_DELAY");
        var config = new EnrichmentConfiguration();
        assertThatThrownBy(() -> config.enrichmentWorker(mock(EnrichmentStore.class), mock(ChatModel.class), new ObjectMapper(), worker(Duration.ofMinutes(5)), chat(false), false)).hasMessageContaining("requires");
        assertThatThrownBy(() -> config.enrichmentWorker(mock(EnrichmentStore.class), mock(ChatModel.class), new ObjectMapper(), worker(Duration.ofMinutes(1)), chat(true), false)).hasMessageContaining("LEASE_DURATION");
    }
}
