package com.fragpicker.integration.visual;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.StreamReadConstraints;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.apache.http.client.config.RequestConfig;
import org.apache.http.client.methods.HttpPost;
import org.apache.http.entity.ContentType;
import org.apache.http.entity.FileEntity;
import org.apache.http.impl.client.CloseableHttpClient;
import org.apache.http.impl.client.HttpClients;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(prefix = "fragpicker.integrations.visual", name = "enabled", havingValue = "true")
public final class VisualClient implements AutoCloseable {
    public enum Status { OK, EMPTY, FAILED, UNAVAILABLE }
    public record Line(String text, Double confidence, List<List<Integer>> polygon) {}
    public record Ocr(Status status, String engine, String text, List<Line> lines) {}
    public record Frame(@com.fasterxml.jackson.annotation.JsonProperty(required = true) long atMs, String dHash, byte[] jpegBase64, Ocr ocr) {}
    public record Result(long durationMs, List<Frame> frames) {}

    public static final class Failure extends RuntimeException {
        private final boolean retryable;
        Failure(String code, boolean retryable) {
            super(code);
            this.retryable = retryable;
        }
        public boolean retryable() { return retryable; }
    }

    private static final long MAX_RESPONSE = 96L * 1024 * 1024;
    private final VisualProperties properties;
    private final CloseableHttpClient client;
    private final ObjectMapper mapper = new ObjectMapper(JsonFactory.builder().streamReadConstraints(
            StreamReadConstraints.builder().maxDocumentLength(MAX_RESPONSE).maxNestingDepth(16)
                    .maxStringLength(4 * 1024 * 1024).build()).build())
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .enable(DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES)
            .disable(DeserializationFeature.ACCEPT_FLOAT_AS_INT);

    public VisualClient(VisualProperties properties) {
        properties.validate();
        this.properties = properties;
        var config = RequestConfig.custom().setConnectTimeout(5000).setConnectionRequestTimeout(5000)
                .setSocketTimeout((int) properties.timeout().toMillis()).build();
        this.client = HttpClients.custom().setDefaultRequestConfig(config).setMaxConnTotal(1)
                .disableAutomaticRetries().disableRedirectHandling().disableCookieManagement()
                .disableContentCompression().build();
    }

    /** Accept only a local MP4 obtained by the server, never a model-supplied URL. */
    public Result analyze(Path video) {
        var request = new HttpPost(properties.endpoint().resolve("/internal/v1/frames?limit="
                + properties.frameLimit() + "&ocr=" + properties.ocr()));
        request.setHeader("Authorization", "Bearer " + properties.token());
        request.setEntity(new FileEntity(video.toFile(), ContentType.create("video/mp4")));
        try {
            long size = Files.size(video);
            if (size == 0 || size > 512L * 1024 * 1024) throw new Failure("VISUAL_INPUT_SIZE", false);
            try (var response = client.execute(request)) {
                int status = response.getStatusLine().getStatusCode();
                if (status != 200) {
                    throw new Failure("VISUAL_HTTP_" + status, status == 408 || status == 429 || status >= 500);
                }
                var body = response.getEntity();
                if (body == null || body.getContentLength() > MAX_RESPONSE) throw invalid();
                var result = mapper.readValue(body.getContent(), Result.class);
                validate(result);
                return result;
            }
        } catch (JsonProcessingException e) {
            throw invalid();
        } catch (IOException e) {
            throw new Failure("VISUAL_IO", true);
        }
    }

    private void validate(Result result) {
        if (result == null || result.durationMs <= 0 || result.durationMs > 14_400_000
                || result.frames == null || result.frames.isEmpty() || result.frames.size() > properties.frameLimit()) {
            throw invalid();
        }
        long last = -1;
        for (var frame : result.frames) {
            if (frame == null || frame.atMs <= last || frame.atMs >= result.durationMs
                    || frame.dHash == null || !frame.dHash.matches("[0-9a-f]{64}")) throw invalid();
            last = frame.atMs;
            var bytes = frame.jpegBase64;
            if (bytes == null || bytes.length < 4 || bytes.length > 3 * 1024 * 1024
                    || bytes[0] != -1 || bytes[1] != -40 || bytes[bytes.length - 2] != -1
                    || bytes[bytes.length - 1] != -39) throw invalid();
            if (properties.ocr()) validateOcr(frame.ocr);
            else if (frame.ocr != null) throw invalid();
        }
    }

    private static void validateOcr(Ocr ocr) {
        if (ocr == null || ocr.status == null) throw invalid();
        if (ocr.status == Status.FAILED || ocr.status == Status.UNAVAILABLE) {
            if (ocr.text != null || ocr.lines != null) throw invalid();
            return;
        }
        if (ocr.engine == null || ocr.engine.isBlank() || ocr.engine.length() > 128
                || ocr.text == null || ocr.text.length() > 65536 || ocr.lines == null
                || ocr.lines.size() > 1000 || (ocr.status == Status.EMPTY) != ocr.lines.isEmpty()) throw invalid();
        for (var line : ocr.lines) {
            if (line == null || line.text == null || line.text.isBlank() || line.confidence == null
                    || !Double.isFinite(line.confidence) || line.confidence < 0 || line.confidence > 1
                    || line.polygon == null || line.polygon.size() != 4) throw invalid();
            for (var point : line.polygon) {
                if (point == null || point.size() != 2 || point.stream().anyMatch(v -> v == null || v < 0 || v > 1280))
                    throw invalid();
            }
        }
        if (!ocr.text.equals(String.join("\n", ocr.lines.stream().map(Line::text).toList()))) throw invalid();
    }

    private static Failure invalid() { return new Failure("VISUAL_BAD_RESPONSE", false); }

    @Override public void close() throws IOException { client.close(); }
}
