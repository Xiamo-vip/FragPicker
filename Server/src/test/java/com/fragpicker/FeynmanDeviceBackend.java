package com.fragpicker;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.boot.SpringApplication;

/** Disposable DB + test classpath only. Production API/worker/SDK, explicit local HTTP model fixture. */
public final class FeynmanDeviceBackend {
    public static void main(String[] args)throws Exception{
        if(!"true".equals(System.getenv("ANDROID_FEYNMAN_FIXTURE")) || System.getenv("DB_URL")==null
            || !System.getenv("DB_URL").matches("jdbc:mysql://127\\.0\\.0\\.1:[0-9]+/fragpicker_test\\?.+"))throw new IllegalStateException("Feynman fixture requires disposable loopback database");
        for(String flag:List.of("AI_CHAT_ENABLED","PARSEVIDEO_ENABLED","OSS_ENABLED","TINGWU_ENABLED","INGESTION_WORKER_ENABLED","MEDIA_WORKER_ENABLED","VISUAL_CLIENT_ENABLED","VISUAL_WORKER_ENABLED","TRANSCRIPTION_WORKER_ENABLED","MEDIA_CLEANUP_ENABLED","KNOWLEDGE_ENRICHMENT_ENABLED","KNOWLEDGE_INDEX_ENABLED","DIGEST_WORKER_ENABLED","DIGEST_SCHEDULE_ENABLED","CLAIMS_MANUAL_COMPARE_ENABLED","REVIEW_GENERATION_ENABLED","FEYNMAN_GENERATION_ENABLED"))
            if(!"false".equals(System.getenv(flag)))throw new IllegalStateException("Feynman fixture requires disabled external services");
        var json=new ObjectMapper();var calls=new AtomicInteger();var provider=com.sun.net.httpserver.HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        provider.createContext("/",x->{
            byte[] bytes;
            try{
                var request=json.readTree(x.getRequestBody());var data=json.readTree(request.path("messages").get(1).path("content").asText());var sources=data.path("sources");var text=data.path("learnerText").asText();
                if(text.isBlank() || sources.isEmpty())throw new IllegalArgumentException("Missing fixture evidence");
                String quote=text.strip();quote=quote.substring(0,quote.offsetByCodePoints(0,Math.min(1000,quote.codePointCount(0,quote.length()))));
                var feedback=json.createObjectNode();feedback.putArray("covered").addObject().put("sourceIndex",0).put("quote",sources.get(0).path("text").asText()).put("learnerQuote",quote).put("feedback","复述与摘录相关，请回看核对适用条件。");feedback.putArray("missing");feedback.putArray("needsChecking");
                var reply=json.createObjectNode().put("id","feynman-fixture").put("object","chat.completion").put("model","device-feynman-fixture");var choice=reply.putArray("choices").addObject().put("index",0).put("finish_reason","stop");choice.putObject("message").put("role","assistant").put("content",feedback.toString());
                reply.putObject("usage").put("prompt_tokens",100).put("completion_tokens",20).put("total_tokens",120);bytes=json.writeValueAsBytes(reply);
                System.out.println("FEYNMAN_DEVICE_PROVIDER_CALL "+calls.incrementAndGet());
            }catch(Exception failure){x.sendResponseHeaders(500,-1);x.close();return;}
            x.getResponseHeaders().set("Content-Type","application/json");x.sendResponseHeaders(200,bytes.length);try(var out=x.getResponseBody()){out.write(bytes);}
        });provider.start();Runtime.getRuntime().addShutdownHook(new Thread(()->provider.stop(0)));
        var options=new ArrayList<>(List.of(args));options.addAll(List.of("--fragpicker.integrations.chat.enabled=true",
            "--fragpicker.integrations.chat.base-url=http://127.0.0.1:"+provider.getAddress().getPort(),"--fragpicker.integrations.chat.api-key=device-fixture-only","--fragpicker.integrations.chat.model=device-feynman-fixture","--fragpicker.integrations.chat.timeout=15s",
            "--fragpicker.feynman.generation.enabled=true","--fragpicker.feynman.generation.poll-delay=1s",
            "--fragpicker.usage.pricing-model=device-feynman-fixture","--fragpicker.usage.input-per-million=1.00000001","--fragpicker.usage.output-per-million=2"));
        SpringApplication.run(FragPickerApplication.class,options.toArray(String[]::new));
    }
}
