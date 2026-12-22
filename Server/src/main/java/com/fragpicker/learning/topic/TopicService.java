package com.fragpicker.learning.topic;

import com.fragpicker.common.api.ApiException;
import com.fragpicker.knowledge.segment.SegmentService.Saved;
import com.fragpicker.user.UserAccountMapper;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.LocalDateTime;
import java.util.*;
import org.springframework.context.annotation.Profile;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;

@Service
@Profile("database")
public class TopicService {
    public record Create(String requestKey, String name, String description) {
        @Override public String toString() { return "TopicCreate[REDACTED]"; }
    }
    public record Edit(Long revision, String name, String description) {
        @Override public String toString() { return "TopicEdit[REDACTED]"; }
    }
    public record Membership(Long revision) {}
    public record Topic(long id, String name, String description, long revision, long fragmentCount,
                        long segmentCount, LocalDateTime createdAt, LocalDateTime updatedAt) {
        @Override public String toString() { return "Topic[id=" + id + "]"; }
    }
    public record Video(long fragmentId, String title, String author, String sourceHost, String status,
                        long segmentCount, LocalDateTime joinedAt) {
        @Override public String toString() { return "TopicVideo[fragmentId=" + fragmentId + "]"; }
    }
    public record Page<T>(List<T> items, Long nextBefore) {}

    private final TopicMapper data;
    private final UserAccountMapper users;
    public TopicService(TopicMapper data, UserAccountMapper users) { this.data = data; this.users = users; }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Topic create(long owner, Create draft) {
        if (draft == null) throw invalid();
        String key = key(draft.requestKey()), name = text(draft.name(), 80, true), description = text(draft.description(), 2000, false);
        String hash = hash(name, description);
        lockOwner(owner);
        var prior = data.byRequest(owner, key);
        if (prior != null) {
            if (!prior.requestHash().equals(hash)) throw conflict("TOPIC_REQUEST_REUSED", "提交标识已用于其他专题内容");
            if (prior.deletedAt() != null) throw new ApiException(HttpStatus.GONE, "TOPIC_DELETED", "专题已删除，不会重新创建");
            return get(owner, prior.id());
        }
        try { data.insert(owner, key, hash, name, description); }
        catch (DuplicateKeyException duplicate) { throw nameTaken(); }
        return get(owner, Objects.requireNonNull(data.byRequest(owner, key)).id());
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Topic get(long owner, long id) {
        positive(id);
        var row = data.get(owner, id);
        if (row == null) throw missing();
        return row;
    }

    public Page<Topic> page(long owner, String keyword, Long fragmentId, Long before, int limit) {
        paging(before, limit);
        if (fragmentId != null) positive(fragmentId);
        String filter = filter(keyword);
        // An unknown/foreign fragment produces the same empty page, never an ownership oracle.
        return page(data.page(owner, filter, fragmentId, before, limit + 1), limit, Topic::id);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Topic edit(long owner, long id, Edit edit) {
        if (edit == null) throw invalid();
        long revision = revision(edit.revision());
        String name = text(edit.name(), 80, true), description = text(edit.description(), 2000, false);
        var current = lock(owner, id, false);
        boolean same = current.name().equals(name) && current.description().equals(description);
        checkRevision(current.revision(), revision, same);
        if (!same) {
            try { if (data.edit(owner, id, name, description) != 1) throw missing(); }
            catch (DuplicateKeyException duplicate) { throw nameTaken(); }
        }
        return get(owner, id);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Topic add(long owner, long topic, long video, Membership input) {
        long revision = revision(input == null ? null : input.revision());
        positive(video);
        var current = lock(owner, topic, false);
        if (data.lockVideo(owner, video) == null) throw sourceMissing();
        boolean same = data.member(owner, topic, video) != null;
        checkRevision(current.revision(), revision, same);
        if (!same) { data.add(owner, topic, video); data.touch(owner, topic); }
        return get(owner, topic);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Topic remove(long owner, long topic, long video, Long expectedRevision) {
        long revision = revision(expectedRevision);
        positive(video);
        var current = lock(owner, topic, false);
        boolean same = data.member(owner, topic, video) == null;
        checkRevision(current.revision(), revision, same);
        if (!same) { data.remove(owner, topic, video); data.touch(owner, topic); }
        return get(owner, topic);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void delete(long owner, long id, Long expectedRevision) {
        long revision = revision(expectedRevision);
        var current = lock(owner, id, true);
        checkRevision(current.revision(), revision, current.deletedAt() != null);
        if (current.deletedAt() == null) {
            data.clearPlans(owner,id);
            data.clear(owner, id);
            data.tombstone(owner, id);
        }
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Page<Video> videos(long owner, long topic, Long before, int limit, String keyword) {
        paging(before, limit);
        String filter = filter(keyword);
        get(owner, topic);
        return page(data.videos(owner, topic, before, limit + 1, filter), limit, Video::fragmentId);
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Page<Saved> segments(long owner, long topic, Long fragmentId, Long before, int limit, String keyword) {
        paging(before, limit);
        if (fragmentId != null) positive(fragmentId);
        String filter = filter(keyword);
        get(owner, topic);
        return page(data.segments(owner, topic, fragmentId, before, limit + 1, filter), limit, Saved::id);
    }

    private TopicMapper.Row lock(long owner, long id, boolean deletedAllowed) {
        positive(id);
        lockOwner(owner); // Same lock order as source/segment deletion and review writes.
        var row = data.lock(owner, id);
        if (row == null || !deletedAllowed && row.deletedAt() != null) throw missing();
        return row;
    }
    private void lockOwner(long owner) {
        var user = owner > 0 ? users.lockById(owner) : null;
        if (user == null || !Boolean.TRUE.equals(user.getEnabled()))
            throw new ApiException(HttpStatus.UNAUTHORIZED, "SESSION_INVALID", "请重新登录");
    }
    private static void checkRevision(long current, long requested, boolean same) {
        // Only immediate identical replay is tolerated. Old replays never reverse a newer membership edit.
        if (requested != current && !(same && requested == current - 1))
            throw conflict("TOPIC_CHANGED", "专题已更新，请刷新后再修改");
    }
    private static <T> Page<T> page(List<T> rows, int limit, java.util.function.ToLongFunction<T> id) {
        var visible = rows.stream().limit(limit).toList();
        return new Page<>(visible, rows.size() > limit ? id.applyAsLong(visible.getLast()) : null);
    }
    private static void paging(Long before, int limit) {
        if (before != null) positive(before);
        if (limit < 1 || limit > 50) throw invalid();
    }
    private static long revision(Long value) { if (value == null || value < 1) throw invalid(); return value; }
    private static void positive(long value) { if (value < 1) throw invalid(); }
    private static String filter(String value) {
        if (value == null || value.isBlank()) return null;
        return text(value, 128, true);
    }
    static String text(String value, int max, boolean required) {
        if (value == null) { if (required) throw invalid(); return ""; }
        String result = value.strip();
        if (result.codePointCount(0, result.length()) > max || result.codePoints().anyMatch(c ->
                Character.getType(c) == Character.SURROGATE || Character.isISOControl(c) && (required || c != '\r' && c != '\n' && c != '\t')))
            throw invalid();
        if (required && result.codePoints().noneMatch(c -> !Character.isWhitespace(c) && !Character.isSpaceChar(c) && Character.getType(c) != Character.FORMAT)) throw invalid();
        return result;
    }
    private static String key(String value) {
        try { if (value == null || !UUID.fromString(value).toString().equals(value)) throw invalid(); return value; }
        catch (IllegalArgumentException bad) { throw invalid(); }
    }
    private static String hash(String name, String description) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest((name + '\0' + description).getBytes(StandardCharsets.UTF_8))); }
        catch (java.security.NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
    }
    private static ApiException invalid() { return new ApiException(HttpStatus.BAD_REQUEST, "INVALID_TOPIC", "请检查专题名称、说明、版本和分页条件"); }
    private static ApiException missing() { return new ApiException(HttpStatus.NOT_FOUND, "TOPIC_UNAVAILABLE", "专题不可用"); }
    private static ApiException sourceMissing() { return new ApiException(HttpStatus.NOT_FOUND, "TOPIC_SOURCE_UNAVAILABLE", "视频不可用"); }
    private static ApiException conflict(String code, String message) { return new ApiException(HttpStatus.CONFLICT, code, message); }
    private static ApiException nameTaken() { return conflict("TOPIC_NAME_EXISTS", "已有同名专题，请选择其他名称"); }
}
