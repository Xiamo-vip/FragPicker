package com.fragpicker.knowledge.search;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import org.junit.jupiter.api.*;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Import;
import static org.assertj.core.api.Assertions.*;

class RerankClientTest {
    private HttpServer server;
    private final AtomicReference<String> body = new AtomicReference<>();
    private final AtomicInteger code = new AtomicInteger(200), calls = new AtomicInteger();
    private final AtomicReference<String> input = new AtomicReference<>(), auth = new AtomicReference<>();
    private URI endpoint;
    @BeforeEach void start() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        body.set(ok("{\"index\":1,\"score\":0.9},{\"index\":0,\"score\":0.1}"));
        server.createContext("/", exchange -> {
            calls.incrementAndGet(); auth.set(exchange.getRequestHeaders().getFirst("Authorization"));
            input.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            exchange.getResponseHeaders().set("Location", "/do-not-follow");
            byte[] bytes = body.get().getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(code.get(), bytes.length);
            try (var out = exchange.getResponseBody()) { out.write(bytes); }
        });
        server.start(); endpoint = URI.create("http://127.0.0.1:" + server.getAddress().getPort());
    }
    @AfterEach void stop() { server.stop(0); }
    static String ok(String items) { return "{\"status\":\"OK\",\"model\":\"" + RerankClient.MODEL + "\",\"items\":[" + items + "]}"; }
    private RerankProperties settings(Duration timeout) { return new RerankProperties(true, endpoint, "fixture-token", timeout, 16); }
    private long deadline() { return System.nanoTime() + TimeUnit.SECONDS.toNanos(3); }
    @Test void sendsOnlyPairedTextAndMapsIndicesNotResponseOrder() throws Exception {
        try (var client = new RerankClient(settings(Duration.ofSeconds(1)))) {
            assertThat(client.score("中文", List.of("重复\n证据", "重复\n证据"), deadline())).containsExactly(.1, .9);
            assertThat(auth.get()).isEqualTo("Bearer fixture-token");
            var payload = new ObjectMapper().readTree(input.get());
            assertThat(payload.size()).isEqualTo(2); assertThat(payload.path("query").asText()).isEqualTo("中文");
            assertThat(payload.path("documents").get(0).asText()).isEqualTo("重复\n证据");
            assertThat(calls.get()).isEqualTo(1);
        }
    }
    @Test void rejectsMalformedOversizedMismatchedDuplicateAndNonFiniteOutput() throws Exception {
        try (var client = new RerankClient(settings(Duration.ofSeconds(1)))) {
            for (String bad : List.of("{}", "null", " ".repeat(8193), ok(""),
                    ok("{\"index\":0,\"score\":0.9},{\"index\":0,\"score\":0.2}"),
                    ok("{\"index\":0.0,\"score\":0.9},{\"index\":1,\"score\":0.2}"),
                    ok("{\"index\":0,\"score\":\"0.9\"},{\"index\":1,\"score\":0.2}"),
                    ok("{\"index\":0,\"score\":1e1000},{\"index\":1,\"score\":0.2}"),
                    ok("{\"index\":0,\"score\":-0.1},{\"index\":1,\"score\":0.2}"),
                    ok("{\"index\":2,\"score\":0.1},{\"index\":1,\"score\":0.2}"),
                    ok("{\"index\":0,\"score\":0.1},{\"index\":1,\"score\":1.1}"),
                    body.get().replace(RerankClient.MODEL, "other:model"), body.get() + "{}",
                    body.get().replace("\"status\":", "\"status\":\"OK\",\"status\":"))) {
                body.set(bad);
                assertThatThrownBy(() -> client.score("private-query", List.of("private-a", "private-b"), deadline()))
                        .isInstanceOf(RerankClient.Failure.class).hasMessageNotContaining("private").hasNoCause();
            }
        }
    }
    @Test void neverFollowsRedirectsOrRetriesFailedCalls() throws Exception {
        try (var client = new RerankClient(settings(Duration.ofSeconds(1)))) {
            for (int status : new int[]{301,307,401,429,503}) {
                code.set(status); int before = calls.get();
                assertThatThrownBy(() -> client.score("q", List.of("a", "b"), deadline())).hasMessage("UNAVAILABLE");
                assertThat(calls.get()).isEqualTo(before + 1);
            }
        }
    }
    @Test void invalidInputsAndExpiredDeadlineNeverSendRequest() throws Exception {
        try (var client = new RerankClient(settings(Duration.ofSeconds(1)))) {
            for (String q : List.of(" ", "x".repeat(257), "a\n", "\ud800"))
                assertThatThrownBy(() -> client.score(q, List.of("a"), deadline())).hasMessage("INVALID_INPUT");
            for (var docs : List.of(List.<String>of(), List.of(" "), Collections.nCopies(17,"x"), List.of("x".repeat(4097))))
                assertThatThrownBy(() -> client.score("q", docs, deadline())).hasMessage("INVALID_INPUT");
            assertThatThrownBy(() -> client.score("q", List.of("a"), System.nanoTime())).hasMessage("TIMEOUT");
            assertThat(calls.get()).isZero();
        }
    }
    @Test void wallClockDeadlineAbortsDrippingBodyAndReleasesSingleSlot() throws Exception {
        server.removeContext("/"); var entered = new CountDownLatch(1);
        server.createContext("/", exchange -> {
            exchange.getRequestBody().readAllBytes(); exchange.sendResponseHeaders(200, 0); entered.countDown();
            try (var out = exchange.getResponseBody()) {
                for (int i = 0; i < 30; i++) { out.write(' '); out.flush(); Thread.sleep(40); }
            } catch (Exception ignored) { }
        });
        try (var client = new RerankClient(settings(Duration.ofMillis(200))); var pool = Executors.newSingleThreadExecutor()) {
            long start = System.nanoTime();
            var first = pool.submit(() -> client.score("q", List.of("a"), deadline()));
            assertThat(entered.await(1,TimeUnit.SECONDS)).isTrue();
            assertThatThrownBy(() -> client.score("q",List.of("a"),deadline())).hasMessage("BUSY");
            assertThatThrownBy(() -> first.get(2,TimeUnit.SECONDS)).hasCauseInstanceOf(RerankClient.Failure.class);
            assertThat(Duration.ofNanos(System.nanoTime()-start)).isLessThan(Duration.ofSeconds(1));
            assertThatThrownBy(() -> client.score("q",List.of("a"),deadline()))
                    .isInstanceOf(RerankClient.Failure.class).hasMessageNotContaining("BUSY");
        }
    }
    @EnableConfigurationProperties(RerankProperties.class) @Import(RerankClient.class) static class Config {}
    @Test void disabledByDefaultAndInvalidRemoteOrSecretConfigurationRejected() {
        var runner = new ApplicationContextRunner().withUserConfiguration(Config.class);
        runner.run(context -> assertThat(context.getBeansOfType(RerankClient.class)).isEmpty());
        runner.withPropertyValues("fragpicker.knowledge.search.rerank.enabled=true",
                "fragpicker.knowledge.search.rerank.endpoint="+endpoint,"fragpicker.knowledge.search.rerank.token=test",
                "fragpicker.knowledge.search.rerank.timeout=1500ms","fragpicker.knowledge.search.rerank.candidates=16")
                .run(context -> assertThat(context).hasSingleBean(RerankClient.class));
        for (String url : List.of("https://example.com", "http://169.254.169.254", "http://127.0.0.1/path",
                "http://user:pass@127.0.0.1", "http://127.0.0.1?q=x", "http://127.00.0.1"))
            assertThatThrownBy(() -> new RerankProperties(true,URI.create(url),"test",Duration.ofSeconds(1),16).validate())
                    .isInstanceOf(IllegalStateException.class);
        assertThat(new RerankProperties(true,endpoint,"private-token",Duration.ofSeconds(1),16).toString())
                .doesNotContain("private-token",endpoint.toString());
    }
}
