package com.fragpicker.ingestion;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fragpicker.integration.oss.StoredMedia;
import com.fragpicker.integration.visual.VisualClient;
import com.fragpicker.knowledge.index.VectorCodec;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
@Profile("database")
public class VisualJobStore {
    public record Completed(long owner,long fragmentId) {}
    public record Pending(long fragmentId, long userId, int attempts, String sourceSha256) {}
    public record Lease(long fragmentId, long userId, int attempt, String sourceSha256, String token) {}
    public record SavedFrame(long atMs, String dHash, StoredMedia media, VisualClient.Ocr ocr,
                             VisualClient.Embedding embedding, VisualClient.Caption caption) {
        public SavedFrame(long atMs, String dHash, StoredMedia media, VisualClient.Ocr ocr, VisualClient.Embedding embedding) {
            this(atMs, dHash, media, ocr, embedding, null);
        }
        public SavedFrame(long atMs, String dHash, StoredMedia media, VisualClient.Ocr ocr) {
            this(atMs, dHash, media, ocr, null);
        }
    }

    private final VisualJobMapper jobs;
    private final ObjectMapper json;
    private final org.springframework.context.ApplicationEventPublisher events;
    private static final int MAX_ATTEMPTS = 3;

    public VisualJobStore(VisualJobMapper jobs, ObjectMapper json) {this(jobs,json,event->{});}
    @org.springframework.beans.factory.annotation.Autowired
    public VisualJobStore(VisualJobMapper jobs,ObjectMapper json,org.springframework.context.ApplicationEventPublisher events) {
        this.jobs=jobs;this.json=json;this.events=events;
    }

    @Transactional
    public boolean enqueue(long owner, long fragment) {
        jobs.enqueue(owner, fragment);
        return jobs.status(owner, fragment) != null;
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Optional<Lease> claim() {
        Pending item = jobs.lockNext();
        if (item == null) return Optional.empty();
        if (item.attempts >= MAX_ATTEMPTS) {
            jobs.exhaust(item);
            return Optional.empty();
        }
        String token = UUID.randomUUID().toString();
        if (jobs.claim(item, token) != 1) throw new IllegalStateException("Visual claim lost");
        return Optional.of(new Lease(item.fragmentId, item.userId, item.attempts + 1, item.sourceSha256, token));
    }

    public boolean renew(Lease lease) { return jobs.renew(lease) == 1; }
    public boolean cancel(long owner, long video) { return jobs.cancel(owner, video) == 1; }
    public boolean retry(long owner, long video) { return jobs.retry(owner, video) == 1; }
    public String status(long owner, long video) { return jobs.status(owner, video); }

    public boolean fail(Lease lease, String code, boolean retryable) {
        if (code == null || !code.matches("[A-Z0-9_]{1,64}")) throw new IllegalArgumentException("Visual error code");
        boolean retry = retryable && lease.attempt < MAX_ATTEMPTS;
        return jobs.finish(lease, retry ? "QUEUED" : "FAILED", code, retry ? 30 * lease.attempt : 0) == 1;
    }

    /** The lease transition and all frame writes commit together, after external I/O. */
    @Transactional
    public boolean complete(Lease lease, List<SavedFrame> frames) {
        return complete(lease, frames, 0);
    }

    @Transactional
    public boolean complete(Lease lease, List<SavedFrame> frames, int captionLimit) {
        if (captionLimit < 0 || captionLimit > 8) throw new IllegalArgumentException("Caption limit");
        int captionCount = 0;
        int generated = 0;
        if (frames.isEmpty() || frames.size() > 60) throw new IllegalArgumentException("Visual frame count");
        boolean text = false, incomplete = false, missingVector = false;
        long previous = -1;
        for (SavedFrame frame : frames) {
            var media = frame.media;
            String key = "users/" + lease.userId + "/fragments/" + lease.fragmentId + "/frame/" + media.sha256();
            if (!key.equals(media.key()) || !media.sha256().matches("[a-f0-9]{64}")
                    || !"image/jpeg".equals(media.contentType()) || media.sizeBytes() <= 0
                    || !frame.dHash.matches("[a-f0-9]{64}") || frame.atMs <= previous)
                throw new IllegalArgumentException("Visual frame metadata");
            previous = frame.atMs;
            if (frame.caption != null) {
                if (++captionCount > captionLimit) throw new IllegalArgumentException("Caption count");
                if (frame.caption.status() == VisualClient.Status.OK) generated++;
            }
            if (frame.embedding != null && frame.embedding.status() != VisualClient.Status.OK) missingVector = true;
            if (frame.ocr != null) {
                switch (frame.ocr.status()) {
                    case OK -> text = true;
                    case FAILED, UNAVAILABLE -> incomplete = true;
                    case EMPTY -> { }
                }
            }
        }
        // A legacy worker may omit all requested captions; keep its frames and OCR.
        boolean missingCaption = generated < Math.min(frames.size(), captionLimit);
        String error = incomplete ? "VISUAL_OCR_INCOMPLETE" : missingVector ? "VISUAL_EMBEDDING_INCOMPLETE"
                : missingCaption ? "VISUAL_CAPTION_INCOMPLETE" : null;
        String state = error != null ? "PARTIAL" : text ? "READY" : "IMAGE_ONLY";
        if (jobs.finish(lease, state, error, 0) != 1) return false;
        for (SavedFrame frame : frames) {
            var ocr = frame.ocr;
            String value = ocr != null && ocr.status() == VisualClient.Status.OK ? ocr.text() : null;
            try {
                if (jobs.insert(lease, frame, ocr == null ? "DISABLED" : ocr.status().name(), value,
                        ocr == null ? null : json.writeValueAsString(ocr)) != 1)
                    throw new IllegalStateException("Missing visual evidence");
                var embedding = frame.embedding;
                if (embedding != null) {
                    byte[] bytes = embedding.status() == VisualClient.Status.OK ? VectorCodec.encode(embedding.vector()) : null;
                    if (jobs.insertEmbedding(lease, frame.atMs, embedding.status().name(), embedding.model(), bytes) != 1)
                        throw new IllegalStateException("Missing visual embedding");
                }
            } catch (JsonProcessingException e) {
                throw new IllegalStateException("Invalid visual evidence");
            }
        }
        if(text)events.publishEvent(new Completed(lease.userId,lease.fragmentId));
        return true;
    }
}
