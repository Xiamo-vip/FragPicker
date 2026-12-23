package com.fragpicker.ingestion;

import com.fragpicker.auth.CurrentUser;
import com.fragpicker.common.api.ApiException;
import com.fragpicker.integration.oss.*;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.http.*;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

@RestController
@Profile("database")
@RequestMapping("/api/v1/visual/{id}")
public class VisualController {
    public record Caption(String status, String model, String text, String sourceKind) {
        @Override public String toString() { return "Caption[status=" + status + "]"; }
    }
    public record Frame(long atMs, String ocrStatus, String ocrText, SignedMediaUrl image, Caption caption,
                        FrameStudyNote studyNote) {
        @Override public String toString() { return "Frame[atMs=" + atMs + "]"; }
    }
    public record Page(long fragmentId, String status, String errorCode, boolean canProcess,
                       List<Frame> frames, Long nextAfterMs) {}
    public record ReferenceFrame(long atMs, SignedMediaUrl image) {}
    public record FrameReference(long fragmentId, long startMs, Long endMs, String purpose,
                                 String relation, Long distanceMs, long maxDistanceMs, ReferenceFrame frame) {}

    private final VisualReadMapper read;
    private final VisualJobStore jobs;
    private final ObjectProvider<OssMediaStorage> storage;
    private final boolean enabled;

    public VisualController(VisualReadMapper read, VisualJobStore jobs, ObjectProvider<OssMediaStorage> storage,
                            @Value("${fragpicker.ingestion.visual-worker.enabled:false}") boolean enabled) {
        this.read = read;
        this.jobs = jobs;
        this.storage = storage;
        this.enabled = enabled;
    }

    @GetMapping
    public ResponseEntity<Page> get(@AuthenticationPrincipal CurrentUser user, @PathVariable long id,
                                    @RequestParam(defaultValue = "-1") long afterMs,
                                    @RequestParam(defaultValue = "10") int limit,
                                    @RequestParam(defaultValue = "false") boolean includeNotes) {
        if (afterMs < -1 || limit < 1 || limit > 20)
            throw new ApiException(HttpStatus.BAD_REQUEST, "VISUAL_PAGE_INVALID", "请检查时间游标和每页数量");
        long owner = user.id();
        var state = owned(owner, id);
        var rows = read.frames(owner, id, afterMs, limit + 1);
        var visible = rows.stream().limit(limit).toList();
        Map<Long, List<FrameStudyNote.Cue>> cues = includeNotes && !visible.isEmpty()
                ? read.cues(owner, id, visible.stream().map(VisualReadMapper.Row::atMs).toList()).stream()
                    .collect(Collectors.groupingBy(FrameStudyNote.Cue::atMs))
                : Map.of();
        var frames = visible.stream().map(row -> new Frame(row.atMs(), row.ocrStatus(),
                row.ocrText(), sign(owner, id, row), "NOT_REQUESTED".equals(row.captionStatus()) ? null
                        : new Caption(row.captionStatus(), row.captionModel(), row.captionText(), "MODEL_INFERENCE"),
                includeNotes ? FrameStudyNote.extract(row.ocrText(), cues.getOrDefault(row.atMs(), List.of())) : null)).toList();
        Long next = rows.size() > limit ? rows.get(limit - 1).atMs() : null;
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(new Page(id, state.status(),
                state.errorCode(), enabled && state.videoStored(), frames, next));
    }

    @GetMapping("/reference")
    public ResponseEntity<FrameReference> reference(@AuthenticationPrincipal CurrentUser user, @PathVariable long id,
                                                   @RequestParam long startMs,
                                                   @RequestParam(required = false) Long endMs) {
        if (!VisualFrameLocator.valid(id, startMs, endMs))
            throw new ApiException(HttpStatus.BAD_REQUEST, "VISUAL_REFERENCE_INVALID", "请检查来源时间区间");
        long owner = user.id();
        owned(owner, id);
        var selected = VisualFrameLocator.locate(read, owner, id, startMs, endMs);
        var row = selected.row();
        var frame = row == null ? null : new ReferenceFrame(row.atMs(), sign(owner, id, row));
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(new FrameReference(id, startMs, endMs,
                "CONTEXT_ONLY", selected.relation().name(), selected.distanceMs(), VisualFrameLocator.MAX_DISTANCE_MS, frame));
    }

    private SignedMediaUrl sign(long owner, long id, VisualReadMapper.Row row) {
        var signer = storage.getIfAvailable();
        if (signer == null) return null;
        try {
            return signer.signedFrame(owner, id, row.bucket(), row.objectKey());
        } catch (OssStorageFailure | IllegalArgumentException unavailable) {
            // Keep OCR evidence usable even when the image is temporarily unavailable.
            return null;
        }
    }

    private VisualReadMapper.State owned(long owner, long id) {
        var state = read.state(owner, id);
        if (state == null) throw new ApiException(HttpStatus.NOT_FOUND, "VISUAL_NOT_FOUND", "未找到视频");
        return state;
    }

    @PostMapping("/{action}")
    public ResponseEntity<Void> change(@AuthenticationPrincipal CurrentUser user, @PathVariable long id,
                                       @PathVariable String action) {
        long owner = user.id();
        var state = owned(owner, id);
        if (!"cancel".equals(action) && !enabled)
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "VISUAL_DISABLED", "视觉服务暂未启用");
        boolean accepted = switch (action) {
            case "start" -> state.videoStored() && jobs.enqueue(owner, id);
            case "cancel" -> jobs.cancel(owner, id);
            case "retry" -> state.videoStored() && jobs.retry(owner, id);
            default -> throw new ApiException(HttpStatus.BAD_REQUEST, "VISUAL_ACTION_INVALID", "未知任务操作");
        };
        if (!accepted) throw new ApiException(HttpStatus.CONFLICT, "VISUAL_STATE_CHANGED", "任务状态已变化，请刷新");
        return ResponseEntity.accepted().cacheControl(CacheControl.noStore()).build();
    }
}
