package com.fragpicker;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.*;
import java.util.*;
import org.springframework.boot.SpringApplication;

/** Test-classpath launcher only: real Java/auth/MySQL/SDK, explicit loopback model fixture. */
public final class ComparisonDeviceBackend {
    public static void main(String[] args) throws Exception {
        if(!"true".equals(System.getenv("ANDROID_COMPARISON_FIXTURE")) || System.getenv("DB_URL")==null
            || !System.getenv("DB_URL").matches("jdbc:mysql://127\\.0\\.0\\.1:[0-9]+/fragpicker_test\\?.+"))
            throw new IllegalStateException("Comparison fixture requires disposable loopback database");
        for(String flag:List.of("AI_CHAT_ENABLED","PARSEVIDEO_ENABLED","OSS_ENABLED","TINGWU_ENABLED","INGESTION_WORKER_ENABLED",
            "MEDIA_WORKER_ENABLED","VISUAL_CLIENT_ENABLED","VISUAL_WORKER_ENABLED","TRANSCRIPTION_WORKER_ENABLED","MEDIA_CLEANUP_ENABLED","KNOWLEDGE_ENRICHMENT_ENABLED","KNOWLEDGE_INDEX_ENABLED","DIGEST_WORKER_ENABLED","DIGEST_SCHEDULE_ENABLED","CLAIMS_MANUAL_COMPARE_ENABLED"))
            if(!"false".equals(System.getenv(flag)))throw new IllegalStateException("Comparison fixture requires external services disabled");
        var json=new ObjectMapper();var provider=com.sun.net.httpserver.HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        provider.createContext("/",x->{
            byte[] bytes;
            try {
                var request=json.readTree(x.getRequestBody());var input=json.readTree(request.path("messages").get(1).path("content").asText());
                var claims=input.path("claims");var assessments=json.createArrayNode();
                outer:for(int i=0;i<claims.size();i++)for(int j=i+1;j<claims.size();j++){
                    var a=claims.get(i);var b=claims.get(j);if(a.path("videoGroup").asInt()==b.path("videoGroup").asInt())continue;
                    var pair=assessments.addObject();pair.put("claimA",a.path("id").asLong());pair.put("claimB",b.path("id").asLong());pair.put("kind","COMPLEMENTARY");
                    pair.put("explanation","本机教学夹具：两侧原文用于验证比较链路，不代表真实模型质量。");pair.put("quoteA",a.path("content").path("quote").asText());pair.put("quoteB",b.path("content").path("quote").asText());break outer;
                }
                String text=json.createObjectNode().set("assessments",assessments).toString();
                var result=json.createObjectNode().put("id","fixture").put("object","chat.completion").put("created",1).put("model","device-comparison-fixture");
                var choice=result.putArray("choices").addObject().put("index",0).put("finish_reason","stop");choice.putObject("message").put("role","assistant").put("content",text);
                result.putObject("usage").put("prompt_tokens",100).put("completion_tokens",10).put("total_tokens",110);bytes=json.writeValueAsBytes(result);
            }catch(Exception failure){x.sendResponseHeaders(500,-1);x.close();return;}
            x.getResponseHeaders().set("Content-Type","application/json");x.sendResponseHeaders(200,bytes.length);try(var out=x.getResponseBody()){out.write(bytes);}
        });provider.start();Runtime.getRuntime().addShutdownHook(new Thread(()->provider.stop(0)));
        var options=new ArrayList<>(List.of(args));options.addAll(List.of(
            "--fragpicker.integrations.chat.enabled=true","--fragpicker.integrations.chat.base-url=http://127.0.0.1:"+provider.getAddress().getPort(),
            "--fragpicker.integrations.chat.api-key=device-fixture-only","--fragpicker.integrations.chat.model=device-comparison-fixture",
            "--fragpicker.integrations.chat.timeout=15s","--fragpicker.knowledge.claims.manual.enabled=true","--fragpicker.knowledge.claims.manual.poll-delay=1s",
            "--fragpicker.usage.pricing-model=device-comparison-fixture","--fragpicker.usage.input-per-million=1.00000001","--fragpicker.usage.output-per-million=2"));
        SpringApplication.run(FragPickerApplication.class,options.toArray(String[]::new));
    }
}
