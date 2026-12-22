package com.fragpicker.knowledge.claim.compare;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fragpicker.integration.chat.ChatModelProperties;
import com.fragpicker.usage.UsageGateway;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.*;
import org.springframework.scheduling.annotation.EnableScheduling;

@Configuration(proxyBeanMethods=false)
@Profile("database")
@EnableScheduling
public class ComparisonConfiguration {
    @Bean ClaimPairComparer claimPairComparer(ObjectMapper json){return new ClaimPairComparer(json);}
    @Bean
    @ConditionalOnProperty(prefix="fragpicker.knowledge.claims.manual",name="enabled",havingValue="true")
    ComparisonWorker comparisonWorker(ComparisonJobStore store,UsageGateway usage,ComparisonJobMapper jobs,ClaimPairComparer comparer,ComparisonProperties properties,ChatModelProperties chat){
        properties.validate();chat.validateEnabled();if(!chat.enabled() || properties.leaseDuration().compareTo(chat.timeout().plusSeconds(30))<0)throw new IllegalStateException("Manual comparison requires enabled model and sufficient lease");
        return new ComparisonWorker(store,usage,jobs,comparer);
    }
}
