package com.fragpicker.knowledge.search;

import com.fasterxml.jackson.core.*;
import com.fasterxml.jackson.databind.*;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import org.apache.http.client.config.RequestConfig;
import org.apache.http.client.methods.HttpPost;
import org.apache.http.entity.ContentType;
import org.apache.http.entity.ByteArrayEntity;
import org.apache.http.impl.client.*;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(prefix="fragpicker.knowledge.search.rerank", name="enabled", havingValue="true")
public final class RerankClient implements AutoCloseable {
    public static final String MODEL = "Xenova/bge-reranker-base:cbd4c47f870c4bb77534e06b8853de9c6e958b82:int8:v1";
    static final class Failure extends RuntimeException {
        Failure(String code) { super(code); }
    }
    private final RerankProperties properties;
    private final Semaphore slot = new Semaphore(1);
    private final CloseableHttpClient http;
    private final ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor(task -> {
        var thread = new Thread(task, "local-rerank-deadline"); thread.setDaemon(true); return thread;
    });
    private final ObjectMapper json = new ObjectMapper(JsonFactory.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .streamReadConstraints(StreamReadConstraints.builder().maxNestingDepth(8)
                    .maxStringLength(512).maxDocumentLength(8192).build()).build())
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);

    public RerankClient(RerankProperties properties) {
        properties.validate(); this.properties = properties;
        final java.net.InetAddress[] addresses;
        try { addresses = java.net.InetAddress.getAllByName(properties.endpoint().getHost()); }
        catch (java.net.UnknownHostException e) { throw new IllegalStateException("Local reranker hostname unavailable"); }
        if (addresses.length == 0 || Arrays.stream(addresses).anyMatch(a -> !a.isLoopbackAddress() && !a.isSiteLocalAddress()))
            throw new IllegalStateException("Reranker must resolve to a local network address");
        // Resolve at startup, not on the interactive request deadline; never follow a new host.
        http = HttpClients.custom().disableAutomaticRetries().disableRedirectHandling()
                .setDnsResolver(host -> addresses.clone()).disableCookieManagement().disableContentCompression()
                .setMaxConnTotal(1).setMaxConnPerRoute(1).build();
    }
    int candidates() { return properties.candidates(); }

    double[] score(String query, List<String> documents, long deadline) {
        if (query == null || query.isBlank() || query.length() > 512 || query.codePointCount(0, query.length()) > 256
                || query.codePoints().anyMatch(Character::isISOControl) || !StandardCharsets.UTF_8.newEncoder().canEncode(query)
                || documents == null || documents.isEmpty() || documents.size() > 16
                || documents.stream().anyMatch(s -> s == null || s.isBlank() || s.length() > 4096
                    || !StandardCharsets.UTF_8.newEncoder().canEncode(s))) throw new Failure("INVALID_INPUT");
        long budget = Math.min(properties.timeout().toNanos(), deadline - System.nanoTime());
        long expires = System.nanoTime() + budget;
        if (budget < TimeUnit.MILLISECONDS.toNanos(20)) throw new Failure("TIMEOUT");
        if (!slot.tryAcquire()) throw new Failure("BUSY");
        HttpPost request = new HttpPost(properties.endpoint().resolve("/internal/v1/rerank"));
        ScheduledFuture<?> abort = null;
        try {
            int millis = (int) Math.max(1, TimeUnit.NANOSECONDS.toMillis(budget));
            request.setConfig(RequestConfig.custom().setConnectionRequestTimeout(millis)
                    .setConnectTimeout(millis).setSocketTimeout(millis).build());
            request.setHeader("Authorization", "Bearer " + properties.token());
            byte[] input = json.writeValueAsBytes(Map.of("query", query, "documents", documents));
            if (input.length > 256 * 1024) throw new Failure("INVALID_INPUT");
            request.setEntity(new ByteArrayEntity(input, ContentType.APPLICATION_JSON));
            abort = timer.schedule(request::abort, budget, TimeUnit.NANOSECONDS);
            try (var response = http.execute(request)) {
                if (response.getStatusLine().getStatusCode() != 200) throw new Failure("UNAVAILABLE");
                var entity = response.getEntity(); if (entity == null) throw new Failure("INVALID_RESPONSE");
                byte[] bytes = entity.getContent().readNBytes(8193);
                if (request.isAborted()) throw new Failure("TIMEOUT");
                if (bytes.length > 8192) throw new Failure("INVALID_RESPONSE");
                var root = json.readTree(bytes);
                if (root == null || !root.isObject() || root.size() != 3 || !root.path("status").asText().equals("OK")
                        || !root.path("model").asText().equals(MODEL) || !root.path("items").isArray()
                        || root.path("items").size() != documents.size()) throw new Failure("INVALID_RESPONSE");
                double[] scores = new double[documents.size()]; boolean[] seen = new boolean[documents.size()];
                for (var item : root.path("items")) {
                    var index = item.path("index"); var score = item.path("score");
                    if (!item.isObject() || item.size() != 2 || !index.isIntegralNumber() || !index.canConvertToInt()
                            || index.intValue() < 0 || index.intValue() >= scores.length || seen[index.intValue()]
                            || !score.isNumber() || !Double.isFinite(score.doubleValue()) || score.doubleValue() < 0
                            || score.doubleValue() > 1) throw new Failure("INVALID_RESPONSE");
                    seen[index.intValue()] = true; scores[index.intValue()] = score.doubleValue();
                }
                if (request.isAborted() || System.nanoTime() >= expires) throw new Failure("TIMEOUT");
                return scores;
            }
        } catch (JsonProcessingException e) {
            throw new Failure("INVALID_RESPONSE");
        } catch (IOException e) {
            throw new Failure(request.isAborted() ? "TIMEOUT" : "UNAVAILABLE");
        } finally {
            if (abort != null) abort.cancel(false);
            request.releaseConnection(); slot.release();
        }
    }
    @Override @jakarta.annotation.PreDestroy public void close() throws IOException { timer.shutdownNow(); http.close(); }
}
