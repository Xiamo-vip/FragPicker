package com.fragpicker.knowledge.segment;

import com.fragpicker.common.api.ApiException;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.util.List;

@Service
@Profile("database")
public class SegmentService {
    public record Draft(Long fragmentId, Long startMs, Long endMs, String note) {
        @Override public String toString() { return "Draft[REDACTED]"; }
    }
    public record Edit(Long revision, String note) {
        @Override public String toString() { return "Edit[REDACTED]"; }
    }
    public record Saved(long id, long fragmentId, long startMs, long endMs, String note, long revision, String title,String sourceOrigin) {
        @org.apache.ibatis.annotations.AutomapConstructor
        public Saved { }
        public Saved(long id,long fragmentId,long startMs,long endMs,String note,long revision,String title){this(id,fragmentId,startMs,endMs,note,revision,title,"USER");}
        @Override public String toString() { return "Saved[id=" + id + "]"; }
    }
    public record Evidence(String sourceKind, long sourceOrdinal, long startMs, long endMs, String excerpt) {
        @Override public String toString() { return "Evidence[REDACTED]"; }
    }
    public record Detail(Saved segment, List<Evidence> evidence) {}
    public record Page(List<Saved> items, Long nextBefore) {}

    private final SegmentMapper data;
    private final com.fragpicker.knowledge.claim.ClaimStore claims;
    public SegmentService(SegmentMapper data){this(data,null);}
    @org.springframework.beans.factory.annotation.Autowired
    public SegmentService(SegmentMapper data,com.fragpicker.knowledge.claim.ClaimStore claims){this.data=data;this.claims=claims;}
    private void owner(long user){if(claims!=null && !claims.lockOwner(user))throw new ApiException(HttpStatus.UNAUTHORIZED,"SESSION_INVALID","请重新登录");}

    @Transactional
    public Saved save(long user, Draft draft) {
        if (draft.fragmentId() == null || draft.fragmentId() <= 0 || draft.startMs() == null || draft.endMs() == null
                || draft.startMs() < 0 || draft.endMs() <= draft.startMs()) throw invalid();
        owner(user);
        var note = note(draft.note());
        // Serialize concurrent saves of the same range and deletion on the owner video.
        var duration = data.lockDuration(user, draft.fragmentId());
        if (duration == null) throw missing();
        if (duration > 0 && draft.endMs() > duration) throw invalid();
        var prior = data.byRange(user, draft);
        if (prior != null) {
            if (!note.isEmpty() && !prior.note().equals(note)) throw conflict();
            if(prior.sourceOrigin().equals("AI_CLAIM")){data.adopt(user,prior.id());return data.get(user,prior.id());}
            return prior;
        }
        data.insert(user, draft, note);
        var saved = data.byRange(user, draft);
        data.snapshot(user, saved.id(), draft);
        data.snapshotFrames(user, saved.id(), draft);
        return saved;
    }

    @Transactional(readOnly = true)
    public Detail detail(long user, long id) {
        var row = data.get(user, id);
        if (row == null) throw missing();
        return new Detail(row, data.evidence(user, id));
    }

    public Page page(long user, Long fragment, Long before, String keyword) {
        if ((fragment != null && fragment <= 0) || (before != null && before <= 0)) throw invalid();
        var filter = note(keyword);
        if (filter.length() > 128) throw invalid();
        var rows = data.page(user, fragment, before, filter.isEmpty() ? null : filter);
        return rows.size() <= 50 ? new Page(rows, null) : new Page(rows.subList(0, 50), rows.get(49).id());
    }

    @Transactional
    public Saved change(long user, long id, Edit edit) {
        if (edit.revision() == null || edit.revision() < 1 || edit.note() == null) throw invalid();
        owner(user);
        var note = note(edit.note());
        int changed = data.edit(user, id, edit.revision(), note);
        var row = data.get(user, id);
        if (row == null) throw missing();
        if (changed == 0 && !row.note().equals(note)) throw conflict();
        return row;
    }

    @Transactional
    public void remove(long user, long id) {
        owner(user);if(claims!=null)claims.beforeSegmentDelete(user,id);
        if (data.remove(user, id) == 0) throw missing();
    }

    private String note(String value) {
        var text = value == null ? "" : value.strip();
        if (text.codePointCount(0, text.length()) > 1000 || text.indexOf(0) >= 0) throw invalid();
        return text;
    }
    private ApiException invalid() { return new ApiException(HttpStatus.BAD_REQUEST, "INVALID_SEGMENT", "请检查片段时间与笔记长度"); }
    private ApiException missing() { return new ApiException(HttpStatus.NOT_FOUND, "SEGMENT_UNAVAILABLE", "片段或视频不可用"); }
    private ApiException conflict() { return new ApiException(HttpStatus.CONFLICT, "SEGMENT_CHANGED", "已存在其他笔记，请刷新后编辑"); }
}
