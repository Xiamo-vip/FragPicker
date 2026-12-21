package com.fragpicker.usage;

import com.fragpicker.integration.chat.ChatModelProperties;
import dev.langchain4j.model.chat.ChatModel;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.*;

@Configuration(proxyBeanMethods=false)
@Profile("database")
public class UsageConfiguration {
    @Bean UsageGateway usageGateway(UsageLedgerService ledger,ChatModelProperties chat,ObjectProvider<ChatModel> models){return new UsageGateway(ledger,chat,models::getObject);}
}
