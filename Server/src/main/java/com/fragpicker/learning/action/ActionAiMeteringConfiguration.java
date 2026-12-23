package com.fragpicker.learning.action;


import com.fasterxml.jackson.databind.ObjectMapper;
import com.fragpicker.integration.chat.ChatModelProperties;
import com.fragpicker.usage.UsageLedgerService;
import dev.langchain4j.model.chat.ChatModel;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.*;

@Configuration(proxyBeanMethods=false)
@Profile("database")
public class ActionAiMeteringConfiguration {
    @Bean ActionAiUsageGateway actionAiUsageGateway(UsageLedgerService usage,ActionAiMapper jobs,ActionAiQueue inputs,ActionAiResponseStore responses,ObjectMapper json,ChatModelProperties properties,ObjectProvider<ChatModel> models){
        return new ActionAiUsageGateway(usage,jobs,inputs,responses,json,properties,models::getObject);
    }
}
