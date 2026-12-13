package com.fragpicker.knowledge.intent;

import com.fragpicker.common.api.ApiException;
import java.util.*;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;

@Service
@Profile("database")
public class IntentService {
    public enum Kind { USE_LATER, LEARNING, PROJECT, INSPIRATION, PRACTICE, EXAM, WATCH_LATER, CUSTOM, NONE }
    public record Choice(String kind, String customLabel) {
        public Choice normalized() {
            Kind type = parse(kind);
            String label = clean(customLabel);
            if ((type == Kind.CUSTOM) != (label != null)) throw invalid();
            return new Choice(type.name(), label);
        }
        @Override public String toString() { return "IntentChoice[redacted]"; }
    }
    public record Edit(String kind, String customLabel, Long revision) {
        @Override public String toString() { return "IntentEdit[redacted]"; }
    }
    public record Item(long fragmentId, String kind, String customLabel, long revision, String title) {
        @Override public String toString() { return "IntentItem[" + fragmentId + "]"; }
    }
    public record Page(List<Item> items, Long nextBefore) {}

    private final IntentMapper data;
    public IntentService(IntentMapper data) { this.data = data; }

    public Item get(long owner, long id) {
        Item item = data.get(owner, id);
        if (item == null) throw missing();
        return item;
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Item change(long owner, long id, Edit edit) {
        if (edit == null || edit.revision() == null || edit.revision() < 0) throw invalid();
        Choice choice = new Choice(edit.kind(), edit.customLabel()).normalized();
        String kind = choice.kind();
        String label = choice.customLabel();
        // The parent exists even before the first intent. Serialize simultaneous first writes and deletion.
        if (data.lock(owner, id) == null) throw missing();
        Item previous = get(owner, id);
        boolean same = previous.kind().equals(kind) && Objects.equals(previous.customLabel(), label);
        if (same && (edit.revision() == previous.revision() || edit.revision() == previous.revision() - 1))
            return previous;
        if (edit.revision() != previous.revision()) throw stale();
        int written = previous.revision() == 0 ? data.insert(owner, id, kind, label)
                : data.replace(owner, id, kind, label, previous.revision());
        if (written != 1) throw stale();
        return get(owner, id);
    }

    public Page page(long owner, String kind, String keyword, Long before, int limit) {
        if (limit < 1 || limit > 50 || before != null && before < 1) throw invalid();
        String filter = kind == null ? null : parse(kind).name();
        var rows = data.list(owner, filter, clean(keyword), before, limit + 1);
        var visible = rows.stream().limit(limit).toList();
        return new Page(visible, rows.size() > limit ? visible.getLast().fragmentId() : null);
    }

    private static String clean(String value) {
        if (value == null) return null;
        String text = value.strip();
        if (text.codePointCount(0, text.length()) > 80 || text.codePoints().anyMatch(c ->
                Character.isISOControl(c) || Character.getType(c) == Character.SURROGATE)
                || text.codePoints().noneMatch(c -> !Character.isWhitespace(c) && !Character.isSpaceChar(c)
                && Character.getType(c) != Character.FORMAT)) throw invalid();
        return text;
    }
    private static Kind parse(String value) {
        if (value == null) throw invalid();
        try { return Kind.valueOf(value); }
        catch (IllegalArgumentException bad) { throw invalid(); }
    }
    private static ApiException invalid() {
        return new ApiException(HttpStatus.BAD_REQUEST, "INVALID_INTENT", "请检查收藏意图和筛选条件");
    }
    private static ApiException stale() {
        return new ApiException(HttpStatus.CONFLICT, "INTENT_CHANGED", "收藏意图已更新，请刷新后再修改");
    }
    private static ApiException missing() {
        return new ApiException(HttpStatus.NOT_FOUND, "FRAGMENT_NOT_FOUND", "未找到投喂记录");
    }
}
