package com.fragpicker.knowledge.similarity;

import com.fragpicker.common.api.ApiException;
import com.fragpicker.knowledge.similarity.DiscoveryMapper.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

@Service
@Profile("database")
public class DiscoveryService {
    public record Page(long fragmentId, long generation, String status, long initialCount, long scanned,
                       long insufficient, int failures, String errorCode, List<Hit> items, Long nextAfter) {}

    private final DiscoveryMapper jobs;
    private final ComparisonMapper sources;
    private final ResourceMatchMapper resources;
    private final ComparisonService comparisons;
    private final TransactionTemplate step;

    public DiscoveryService(DiscoveryMapper jobs, ComparisonMapper sources, ResourceMatchMapper resources,
                            ComparisonService comparisons, PlatformTransactionManager transactions) {
        this.jobs = jobs;
        this.sources = sources;
        this.resources = resources;
        this.comparisons = comparisons;
        step = new TransactionTemplate(transactions);
        step.setTimeout(20);
        step.setIsolationLevel(TransactionTemplate.ISOLATION_READ_COMMITTED);
    }

    @Transactional
    public Page start(long owner, long id, long expected) {
        if (expected < 0 || expected == Long.MAX_VALUE) throw invalid();
        if (sources.lock(owner, id) == null) throw missing();
        var previous = jobs.lock(owner, id);
        long current = previous == null ? 0 : previous.generation();
        // Replay of the same submission, or a second click while that generation is active.
        if (previous != null && (current == expected + 1 ||
                current == expected && previous.status().equals("PENDING"))) return page(previous, 0, 20);
        if (current != expected) throw stale();
        if (previous != null) jobs.remove(owner, id);
        jobs.create(owner, id, current+1, ContentComparison.VERSION, jobs.bounds(owner, id));
        return page(jobs.get(owner, id), 0, 20);
    }

    @Transactional
    public Page cancel(long owner, long id, long generation) {
        var run = jobs.lock(owner, id);
        if (run == null) throw missing();
        if (run.generation() != generation) throw stale();
        if (run.status().equals("PENDING")) jobs.cancel(run);
        return page(jobs.get(owner, id), 0, 20);
    }

    @Transactional(readOnly = true)
    public Page get(long owner, long id, Long generation, long after, int limit) {
        if (limit < 1 || limit > 50 || after < 0 || (after != 0 && generation == null)) throw invalid();
        if (resources.source(owner, id) == null) throw missing();
        var run = jobs.get(owner, id);
        if (generation != null && (run == null ? 0 : run.generation()) != generation) throw stale();
        if (run == null) return new Page(id, 0, "NOT_STARTED", 0, 0, 0, 0, null, List.of(), null);
        return page(run, after, limit);
    }

    private Page page(Run run, long after, int limit) {
        var rows = jobs.page(run, after, limit+1);
        var items = rows.stream().limit(limit).toList();
        return new Page(run.fragmentId(), run.generation(), run.status(), run.initialCount(), run.scanned(),
                run.insufficient(), run.failures(), run.errorCode(), items,
                rows.size() > limit ? items.getLast().fragmentId() : null);
    }

    // Never hold a transaction for the full library. A crash rolls back both the pair and its cursor.
    public boolean runOnce() {
        var claim = new AtomicReference<Run>();
        try {
            return Boolean.TRUE.equals(step.execute(tx -> {
                var run = jobs.next();
                if (run == null) return false;
                claim.set(run);
                if (!run.algorithmVersion().equals(ContentComparison.VERSION)) {
                    jobs.failed(run, "VERSION_CHANGED");
                    return true;
                }
                var ids = jobs.candidates(run);
                if (ids.isEmpty()) {
                    jobs.advance(run, run.cursorId(), 0, 0, true);
                    return true;
                }
                long candidate = ids.getFirst();
                var match = comparisons.discover(run.userId(), run.fragmentId(), candidate);
                if (match != null && match.comparable() && !"NO_STRONG_MATCH".equals(match.relation()))
                    jobs.hit(run, candidate);
                jobs.advance(run, candidate, 1, match == null || !match.comparable() ? 1 : 0, ids.size() == 1);
                return true;
            }));
        } catch (RuntimeException failure) {
            if (claim.get() == null) throw failure;
            // A concurrent successful retry, cancellation, deletion or restart invalidates this failure.
            step.executeWithoutResult(tx -> jobs.failed(claim.get(), "COMPARISON_FAILED"));
            return true;
        }
    }

    private static ApiException missing() {
        return new ApiException(HttpStatus.NOT_FOUND, "FRAGMENT_NOT_FOUND", "未找到投喂记录或任务");
    }
    private static ApiException invalid() {
        return new ApiException(HttpStatus.BAD_REQUEST, "INVALID_DISCOVERY", "请检查任务版本和分页参数");
    }
    private static ApiException stale() {
        return new ApiException(HttpStatus.CONFLICT, "DISCOVERY_CHANGED", "任务已更新，请刷新后再操作");
    }
}
