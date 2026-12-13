package com.fragpicker.integration.visual;

import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Import;

import static org.junit.jupiter.api.Assertions.*;

class VisualClientTest {
    @TempDir Path folder;

    private VisualProperties settings(URI endpoint) {
        return new VisualProperties(true, endpoint, "test-only", 3, true, Duration.ofSeconds(30));
    }

    @EnableConfigurationProperties(VisualProperties.class)
    @Import(VisualClient.class)
    static class Config {}

    @Test void disabledByDefaultAndBindsOnlyConfiguredClient() {
        var runner = new ApplicationContextRunner().withUserConfiguration(Config.class);
        runner.run(context -> assertTrue(context.getBeansOfType(VisualClient.class).isEmpty()));
        runner.withPropertyValues("fragpicker.integrations.visual.enabled=true",
                "fragpicker.integrations.visual.endpoint=http://127.0.0.1:8091",
                "fragpicker.integrations.visual.token=test-only",
                "fragpicker.integrations.visual.frame-limit=60",
                "fragpicker.integrations.visual.ocr=true",
                "fragpicker.integrations.visual.timeout=10m")
                .run(context -> assertEquals(1, context.getBeansOfType(VisualClient.class).size()));
    }

    @Test void onlyScoresFiniteUnitVectorsFromTheSameModel() {
        float[] values = new float[512];
        values[0] = 1;
        var original = new VisualClient.Embedding(VisualClient.Status.OK, "test:v1", values);
        values[0] = -1;
        original.vector()[0] = 0;
        assertEquals(-1, original.similarity(new VisualClient.Embedding(VisualClient.Status.OK, "test:v1", values)));
        assertThrows(IllegalArgumentException.class, () -> original.similarity(
                new VisualClient.Embedding(VisualClient.Status.OK, "test:v2", values)));
        for (var failed : new VisualClient.Status[]{VisualClient.Status.FAILED, VisualClient.Status.UNAVAILABLE}) {
            assertThrows(IllegalArgumentException.class,
                    () -> original.similarity(new VisualClient.Embedding(failed, null, null)));
            assertThrows(VisualClient.Failure.class, () -> new VisualClient.Embedding(failed, "test", values));
        }
        for (var bad : new float[]{Float.NaN, Float.POSITIVE_INFINITY, 0f, 0.5f}) {
            values[0] = bad;
            assertThrows(VisualClient.Failure.class, () -> new VisualClient.Embedding(VisualClient.Status.OK, "test", values));
        }
        assertThrows(VisualClient.Failure.class,
                () -> new VisualClient.Embedding(VisualClient.Status.OK, "test", new float[511]));
    }

    @Test void captionsRejectMalformedStatusAndHideGeneratedText() {
        var ok = new VisualClient.Caption(VisualClient.Status.OK, "model:v1", "private caption");
        assertFalse(ok.toString().contains("private"));
        assertThrows(VisualClient.Failure.class, () -> new VisualClient.Caption(VisualClient.Status.FAILED, null, "text"));
        assertThrows(VisualClient.Failure.class, () -> new VisualClient.Caption(VisualClient.Status.OK, null, "text"));
        for (var bad : List.of(" ", "x".repeat(513), "foo\nbar"))
            assertThrows(VisualClient.Failure.class, () -> new VisualClient.Caption(VisualClient.Status.OK, "test", bad));
        assertThrows(IllegalStateException.class, () -> new VisualClient(new VisualProperties(true,
                URI.create("http://127.0.0.1:8091"), "test-only", 4, true, Duration.ofSeconds(30), false, 9)));
    }

    @Test void invalidConfigDoesNotExposeCredentials() {
        var props = settings(URI.create("file:///tmp/test"));
        assertFalse(props.toString().contains("test-only"));
        assertThrows(IllegalStateException.class, () -> new VisualClient(props));
    }

    @Test void classifiesErrorsAndNeverFollowsRedirects() throws Exception {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        var status = new AtomicInteger();
        var count = new AtomicInteger();
        server.createContext("/", exchange -> {
            count.incrementAndGet();
            exchange.getRequestBody().readAllBytes();
            exchange.getResponseHeaders().set("Location", "/elsewhere");
            byte[] body = "private message".getBytes();
            exchange.sendResponseHeaders(status.get(), body.length);
            try (var out = exchange.getResponseBody()) { out.write(body); }
        });
        server.start();
        try (var client = new VisualClient(settings(URI.create("http://127.0.0.1:" + server.getAddress().getPort())))) {
            Path video = Files.writeString(folder.resolve("test.mp4"), "sample");
            for (var code : new int[]{401, 422, 307, 429, 503, 200}) {
                status.set(code);
                var failure = assertThrows(VisualClient.Failure.class, () -> client.analyze(video));
                assertEquals(code == 429 || code == 503, failure.retryable());
                assertFalse(failure.getMessage().contains("private"));
            }
            for (String invalid : new String[]{" ", "条".repeat(257), "a\nb"}) {
                assertThrows(VisualClient.Failure.class, () -> client.embedText(invalid));
            }
            assertEquals(6, count.get());
            for (int code : new int[]{401, 307, 429, 503, 200}) {
                status.set(code);
                var failure = assertThrows(VisualClient.Failure.class, () -> client.embedText("private query"));
                assertEquals(code == 429 || code == 503, failure.retryable());
                assertFalse(failure.getMessage().contains("private"));
            }
            assertEquals(11, count.get());
        } finally {
            server.stop(0);
        }
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "RUN_CLIP_TESTS", matches = "1")
    @EnabledIfEnvironmentVariable(named = "VISUAL_TEST_LOCAL", matches = "1")
    void localClipMatchesTextAndFramesAcrossHttp() throws Exception {
        var props = new VisualProperties(true, URI.create(System.getenv("VISUAL_TEST_URL")),
                System.getenv("VISUAL_TEST_TOKEN"), 3, true, Duration.ofSeconds(60));
        try (var client = new VisualClient(props)) {
            var text = client.embedText("知识检索");
            var result = client.analyze(Path.of(System.getenv("VISUAL_TEST_FILE")), true);
            assertEquals(3, result.frames().size());
            for (var frame : result.frames()) {
                assertEquals(VisualClient.Status.OK, frame.ocr().status());
                assertEquals(VisualClient.Status.OK, frame.semantic().status());
                assertEquals(text.model(), frame.semantic().model());
                assertTrue(Double.isFinite(text.similarity(frame.semantic())));
            }
        }
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "VISUAL_TEST_LOCAL", matches = "1")
    void readsRealSilentFramesAndOcr() throws Exception {
        var props = new VisualProperties(true, URI.create(System.getenv("VISUAL_TEST_URL")),
                System.getenv("VISUAL_TEST_TOKEN"), 3, true, Duration.ofSeconds(60));
        try (var client = new VisualClient(props)) {
            var result = client.analyze(Path.of(System.getenv("VISUAL_TEST_FILE")));
            assertEquals(4000, result.durationMs());
            assertEquals(3, result.frames().size());
            String[] expected = {"知识检索", "知识复习", "12345"};
            long[] times = {0, 2000, 3000};
            for (int i = 0; i < expected.length; i++) {
                var frame = result.frames().get(i);
                assertEquals(times[i], frame.atMs());
                assertEquals(VisualClient.Status.OK, frame.ocr().status());
                assertTrue(frame.ocr().text().replace(" ", "").contains(expected[i]));
                assertTrue(frame.jpegBase64().length > 100);
                assertNull(frame.semantic());
            }
        }
    }
}
