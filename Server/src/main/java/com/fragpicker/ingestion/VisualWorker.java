package com.fragpicker.ingestion;

import com.fragpicker.ingestion.deletion.DeletionMapper;
import com.fragpicker.integration.media.MediaDownloadProperties;
import com.fragpicker.integration.oss.MediaKind;
import com.fragpicker.integration.oss.OssMediaStorage;
import com.fragpicker.integration.oss.OssStorageFailure;
import com.fragpicker.integration.visual.VisualClient;
import com.fragpicker.integration.visual.VisualProperties;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import java.nio.file.Files;
import java.time.Duration;
import java.util.ArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

@Component
@Profile("database")
@ConditionalOnProperty(prefix = "fragpicker.ingestion.visual-worker", name = "enabled", havingValue = "true")
public class VisualWorker {
    private static final org.slf4j.Logger LOG = LoggerFactory.getLogger(VisualWorker.class);
    private final VisualJobStore jobs;
    private final StoredMediaMapper media;
    private final VisualClient client;
    private final boolean semantic;
    private final int captionLimit;
    private final OssMediaStorage storage;
    private final DeletionMapper deletions;
    private final MediaDownloadProperties download;
    // A long CPU inference must not occupy the scheduler used by transcription and daily digests.
    private final java.util.concurrent.ScheduledExecutorService executor =
            Executors.newSingleThreadScheduledExecutor(Thread.ofPlatform().daemon().name("visual-worker").factory());

    public VisualWorker(VisualJobStore jobs, StoredMediaMapper media, VisualClient client,
                        OssMediaStorage storage, DeletionMapper deletions, MediaDownloadProperties download,
                        VisualProperties properties) {
        if (properties.timeout().compareTo(Duration.ofMinutes(13)) > 0)
            throw new IllegalStateException("Visual timeout exceeds the lease budget");
        this.jobs = jobs;
        this.media = media;
        this.client = client;
        this.semantic = properties.semantic();
        this.captionLimit = properties.captionLimit();
        this.storage = storage;
        this.deletions = deletions;
        this.download = download;
    }

    @PostConstruct
    void start() {
        executor.scheduleWithFixedDelay(() -> {
            try { runOnce(); }
            catch (Exception ex) { LOG.warn("Visual poll failed: {}", ex.getClass().getSimpleName()); }
        }, 5, 5, TimeUnit.SECONDS);
    }

    @PreDestroy
    void stop() { executor.shutdownNow(); }

    boolean runOnce() {
        var lease = jobs.claim().orElse(null);
        if (lease == null) return false;
        boolean uploading = false;
        boolean committed = false;
        try {
            var source = media.find(lease.fragmentId(), lease.userId(), MediaKind.VIDEO);
            if (source == null || !source.sha256().equals(lease.sourceSha256())
                    || !source.objectKey().endsWith("/" + lease.sourceSha256())) {
                jobs.fail(lease, "VISUAL_SOURCE_CHANGED", false);
                return true;
            }
            if (!"video/mp4".equals(source.contentType())) {
                jobs.fail(lease, "VISUAL_FORMAT_UNSUPPORTED", false);
                return true;
            }

            VisualClient.Result result;
            try (var input = storage.visualInput(lease.userId(), lease.fragmentId(), source.bucket(),
                    source.objectKey(), source.sizeBytes(), download.tempDirectory())) {
                if (!jobs.renew(lease)) return true;
                result = client.analyze(input.file(), semantic);
            }
            var saved = new ArrayList<VisualJobStore.SavedFrame>();
            for (var frame : result.frames()) {
                if (!jobs.renew(lease)) return true;
                var embedding = frame.semantic();
                if (semantic && embedding == null) {
                    // A pre-CLIP worker ignores the request flag. Preserve OCR and report the missing feature.
                    embedding = new VisualClient.Embedding(VisualClient.Status.UNAVAILABLE, null, null);
                }
                var path = Files.createTempFile(download.tempDirectory(), "frame-", ".jpg");
                try {
                    Files.write(path, frame.jpegBase64());
                    uploading = true;
                    var object = storage.putFrame(lease.userId(), lease.fragmentId(), path);
                    saved.add(new VisualJobStore.SavedFrame(frame.atMs(), frame.dHash(), object, frame.ocr(), embedding, frame.caption()));
                } finally {
                    Files.deleteIfExists(path);
                }
            }
            committed = jobs.complete(lease, saved, captionLimit);
        } catch (VisualClient.Failure e) {
            jobs.fail(lease, e.getMessage(), e.retryable());
        } catch (OssStorageFailure e) {
            jobs.fail(lease, "VISUAL_OSS_" + e.code().name(), e.retryable());
        } catch (Exception e) {
            LOG.warn("Visual task failed: {}", e.getClass().getSimpleName());
            jobs.fail(lease, "VISUAL_INTERNAL", true);
        } finally {
            if (uploading && !committed) deletions.rescanLateUpload(lease.userId(), lease.fragmentId());
        }
        return true;
    }
}
