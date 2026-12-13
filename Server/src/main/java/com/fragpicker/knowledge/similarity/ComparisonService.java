package com.fragpicker.knowledge.similarity;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fragpicker.common.api.ApiException;
import com.fragpicker.knowledge.embedding.LocalEmbeddingService;
import com.fragpicker.knowledge.index.UnicodeChunker;
import com.fragpicker.knowledge.similarity.ContentComparison.*;
import java.security.MessageDigest;
import java.util.*;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Profile("database")
public class ComparisonService {
    private final ResourceMatchMapper resources;
    private final ComparisonMapper data;
    private final ObjectMapper json;

    public ComparisonService(ResourceMatchMapper resources, ComparisonMapper data, ObjectMapper json) {
        this.resources = resources;
        this.data = data;
        this.json = json;
    }

    ContentComparison.Profile load(long owner, long id) {
        var source = resources.source(owner, id);
        if (source == null) throw missing();
        return new ContentComparison.Profile(source, data.frames(owner, id), data.sentences(owner, id),
                data.chunks(owner, id, LocalEmbeddingService.MODEL_ID, UnicodeChunker.VERSION, UnicodeChunker.LEGACY_VERSION));
    }

    @Transactional(timeout = 15)
    public Result compare(long owner, long id, long reference) {
        if (id <= 0 || reference <= 0 || id == reference)
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_PAIR", "请选择两条不同的视频");
        return evaluate(owner, id, reference, false);
    }

    // Caller owns the transaction that also advances the discovery cursor.
    Result discover(long owner, long id, long reference) {
        return evaluate(owner, id, reference, true);
    }

    private Result evaluate(long owner, long id, long reference, boolean discovery) {
        long lo = Math.min(id, reference), hi = Math.max(id, reference);
        if (data.lock(owner, lo) == null || data.lock(owner, hi) == null) {
            if (discovery) return null;
            throw missing();
        }
        var lower = load(owner, lo);
        var higher = load(owner, hi);
        // Persist only the canonical direction, never signed URLs, raw text, notes or vectors.
        var canonical = ContentComparison.compare(higher, lower);
        if (canonical.comparable() && !(discovery && "NO_STRONG_MATCH".equals(canonical.relation()))) {
            try {
                byte[] digest = MessageDigest.getInstance("SHA-256").digest(json.writeValueAsBytes(List.of(lower, higher)));
                var links = canonical.passages().stream().map(p -> List.of(p.current().ordinal(), p.reference().ordinal())).toList();
                String evidence = json.writeValueAsString(Map.of("relation", canonical.relation(), "sampled", canonical.sampled(),
                        "invalidVectors", canonical.invalidVectors(), "higherToLower", links, "frames", canonical.framePairs()));
                data.save(owner, lo, hi, canonical, digest, evidence);
            } catch (java.security.NoSuchAlgorithmException | java.io.IOException failure) {
                throw new IllegalStateException("Comparison serialization failed", failure);
            }
        } else data.clear(owner, lo, hi);
        return discovery || id == hi ? canonical : ContentComparison.compare(lower, higher);
    }

    private static ApiException missing() {
        return new ApiException(HttpStatus.NOT_FOUND, "FRAGMENT_NOT_FOUND", "未找到投喂记录");
    }
}
