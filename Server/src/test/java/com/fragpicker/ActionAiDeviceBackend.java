package com.fragpicker;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.boot.SpringApplication;

/** Test classpath only. Production business code + actual SDK, with an explicit loopback provider fixture. */
public final class ActionAiDeviceBackend {
    public static void main(String[] args)throws Exception{
        if(!"true".equals(System.getenv("ANDROID_ACTION_AI_FIXTURE")) || System.getenv("DB_URL")==null
            || !System.getenv("DB_URL").matches("jdbc:mysql://127\\.0\\.0\\.1:[0-9]+/fragpicker_test\\?.+"))throw new IllegalStateException("Action AI fixture requires disposable loopback database");
        for(String flag:List.of("AI_CHAT_ENABLED","PARSEVIDEO_ENABLED","OSS_ENABLED","TINGWU_ENABLED","INGESTION_WORKER_ENABLED","MEDIA_WORKER_ENABLED","VISUAL_CLIENT_ENABLED","VISUAL_WORKER_ENABLED","TRANSCRIPTION_WORKER_ENABLED","MEDIA_CLEANUP_ENABLED","KNOWLEDGE_ENRICHMENT_ENABLED","KNOWLEDGE_INDEX_ENABLED","DIGEST_WORKER_ENABLED","DIGEST_SCHEDULE_ENABLED","CLAIMS_MANUAL_COMPARE_ENABLED","REVIEW_GENERATION_ENABLED","FEYNMAN_GENERATION_ENABLED","ACTION_AI_ENABLED"))
            if(!"false".equals(System.getenv(flag)))throw new IllegalStateException("Action AI fixture requires disabled external services");
        var json=new ObjectMapper();var calls=new AtomicInteger();var provider=com.sun.net.httpserver.HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        provider.createContext("/",x->{
            byte[] bytes;
            try{
                var request=json.readTree(x.getRequestBody());var input=json.readTree(request.path("messages").get(1).path("content").asText());var sources=input.path("sources");
                var items=json.createArrayNode();if(!sources.isEmpty()){
                    var item=items.addObject().put("title","练习求导并核对输出").put("steps","根据原文先手算导数，再记录变化率并核对结果；实践前核对适用条件。").put("sourceIndex",0).put("quote",sources.get(0).path("text").asText());item.putArray("conditions");
                }
                var result=json.createObjectNode().put("id","action-fixture").put("object","chat.completion").put("model","device-action-fixture");var choice=result.putArray("choices").addObject().put("index",0).put("finish_reason","stop");choice.putObject("message").put("role","assistant").put("content",json.createObjectNode().set("actions",items).toString());
                result.putObject("usage").put("prompt_tokens",100).put("completion_tokens",20).put("total_tokens",120);bytes=json.writeValueAsBytes(result);
                System.out.println("ACTION_AI_DEVICE_PROVIDER_CALL "+calls.incrementAndGet());
            }catch(Exception failure){x.sendResponseHeaders(500,-1);x.close();return;}
            x.getResponseHeaders().set("Content-Type","application/json");x.sendResponseHeaders(200,bytes.length);try(var out=x.getResponseBody()){out.write(bytes);}
        });provider.start();Runtime.getRuntime().addShutdownHook(new Thread(()->provider.stop(0)));
        var options=new ArrayList<>(List.of(args));options.addAll(List.of("--fragpicker.integrations.chat.enabled=true",
            "--fragpicker.integrations.chat.base-url=http://127.0.0.1:"+provider.getAddress().getPort(),"--fragpicker.integrations.chat.api-key=device-fixture-only","--fragpicker.integrations.chat.model=device-action-fixture","--fragpicker.integrations.chat.timeout=15s",
            "--fragpicker.actions.ai.enabled=true","--fragpicker.actions.ai.poll-delay=1s",
            "--fragpicker.usage.pricing-model=device-action-fixture","--fragpicker.usage.input-per-million=1.00000001","--fragpicker.usage.output-per-million=2"));
        SpringApplication.run(FragPickerApplication.class,options.toArray(String[]::new));
    }
}
