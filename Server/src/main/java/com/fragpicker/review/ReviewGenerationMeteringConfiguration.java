package com.fragpicker.review;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fragpicker.integration.chat.ChatModelProperties;
import com.fragpicker.usage.UsageLedgerService;
import dev.langchain4j.model.chat.ChatModel;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.*;

@Configuration(proxyBeanMethods=false)
@Profile("database")
public class ReviewGenerationMeteringConfiguration {
    @Bean ReviewUsageGateway reviewUsageGateway(UsageLedgerService ledger,ReviewGenerationMapper jobs,ReviewGenerationResponseStore responses,ObjectMapper json,ChatModelProperties properties,ObjectProvider<ChatModel> models){
        return new ReviewUsageGateway(ledger,jobs,responses,json,properties,models::getObject);
    }
}
