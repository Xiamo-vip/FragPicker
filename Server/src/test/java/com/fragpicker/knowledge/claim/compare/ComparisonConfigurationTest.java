package com.fragpicker.knowledge.claim.compare;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fragpicker.integration.chat.ChatModelProperties;
import com.fragpicker.usage.UsageGateway;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.scheduling.config.ScheduledTaskHolder;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class ComparisonConfigurationTest {
    private ApplicationContextRunner runner(boolean enabled,boolean model,Duration lease){return new ApplicationContextRunner().withUserConfiguration(ComparisonConfiguration.class)
        .withPropertyValues("spring.profiles.active=database","fragpicker.knowledge.claims.manual.enabled="+enabled,"fragpicker.knowledge.claims.manual.poll-delay=24h")
        .withBean(ComparisonProperties.class,()->new ComparisonProperties(enabled,Duration.ofHours(24),lease,3))
        .withBean(ChatModelProperties.class,()->new ChatModelProperties(model,"http://127.0.0.1:1","fixture-only","fixture",Duration.ofSeconds(60),2048))
        .withBean(ObjectMapper.class,ObjectMapper::new).withBean(ComparisonJobStore.class,()->mock(ComparisonJobStore.class))
        .withBean(UsageGateway.class,()->mock(UsageGateway.class)).withBean(ComparisonJobMapper.class,()->mock(ComparisonJobMapper.class));}
    @Test void defaultDisabledDoesNotRegisterPaidWorker(){runner(false,false,Duration.ofMinutes(5)).run(c->{assertThat(c).hasNotFailed();assertThat(c).doesNotHaveBean(ComparisonWorker.class);assertThat(c).hasSingleBean(ClaimPairComparer.class);});}
    @Test void explicitEnabledUsesSingleScheduledWorker(){runner(true,true,Duration.ofMinutes(5)).run(c->{assertThat(c).hasNotFailed();assertThat(c).hasSingleBean(ComparisonWorker.class);assertThat(c.getBean(ScheduledTaskHolder.class).getScheduledTasks()).hasSize(1);verifyNoInteractions(c.getBean(UsageGateway.class));});}
    @Test void enabledNeedsModelAndSufficientLease(){runner(true,false,Duration.ofMinutes(5)).run(c->assertThat(c).hasFailed());runner(true,true,Duration.ofSeconds(30)).run(c->assertThat(c).hasFailed());}
}
