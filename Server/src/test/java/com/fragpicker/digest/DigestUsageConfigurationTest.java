package com.fragpicker.digest;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fragpicker.integration.chat.ChatModelProperties;
import com.fragpicker.usage.UsageGateway;
import dev.langchain4j.model.chat.ChatModel;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.test.util.ReflectionTestUtils;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class DigestUsageConfigurationTest {
    private ApplicationContextRunner context(){
        return new ApplicationContextRunner().withPropertyValues("spring.profiles.active=database")
            .withUserConfiguration(DigestWorkerConfiguration.class)
            .withPropertyValues("fragpicker.digest.worker.enabled=true","fragpicker.digest.worker.poll-delay=1h")
            .withBean(DigestStore.class,()->mock(DigestStore.class))
            .withBean(DailyDigestGenerator.class,()->mock(DailyDigestGenerator.class))
            .withBean(ChatModel.class,()->mock(ChatModel.class))
            .withBean(ObjectMapper.class,ObjectMapper::new)
            .withBean(ChatModelProperties.class,()->new ChatModelProperties(true,"https://fixture.invalid","fixture-only","usage-model",Duration.ofSeconds(30),128))
            .withBean(DigestJobProperties.class,()->new DigestJobProperties(true,Duration.ofSeconds(2),Duration.ofSeconds(120)));
    }
    @Test void productionBeanRequiresAndUsesMeteredGateway(){
        var gateway=mock(UsageGateway.class);
        context().withBean(UsageGateway.class,()->gateway).run(c->{
            assertThat(c).hasNotFailed().hasSingleBean(DigestWorker.class);
            assertThat(ReflectionTestUtils.getField(c.getBean(DigestWorker.class),"usage")).isSameAs(gateway);
        });
    }
    @Test void enabledWorkerCannotSilentlyStartWithoutMetering(){
        context().run(c->{assertThat(c).hasFailed();assertThat(c.getStartupFailure()).hasStackTraceContaining("UsageGateway");});
    }
    @Test void disabledWorkerDoesNotRequireGatewayOrCreateCalls(){
        context().withPropertyValues("fragpicker.digest.worker.enabled=false").run(c->assertThat(c).hasNotFailed().doesNotHaveBean(DigestWorker.class));
    }
}
