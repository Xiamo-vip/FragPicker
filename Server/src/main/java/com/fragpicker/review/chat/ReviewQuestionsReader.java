package com.fragpicker.review.chat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fragpicker.common.api.ApiException;
import com.fragpicker.knowledge.segment.SegmentMapper;
import com.fragpicker.review.*;
import com.fragpicker.user.UserAccountMapper;
import dev.langchain4j.data.message.SystemMessage;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;

/** Read-only evidence preparation. The existing main chat round generates the JSON, not a second model here. */
@Service
@Profile("database")
@Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ,propagation=Propagation.REQUIRES_NEW,timeout=30)
public class ReviewQuestionsReader {
    private final UserAccountMapper users;private final SegmentMapper segments;private final ReviewQuestionsRangeMapper ranges;
    private final ReviewDraftSourceMapper sources;private final ObjectMapper json;
    public ReviewQuestionsReader(UserAccountMapper users,SegmentMapper segments,ReviewQuestionsRangeMapper ranges,ReviewDraftSourceMapper sources,ObjectMapper json) {
        this.users=users;this.segments=segments;this.ranges=ranges;this.sources=sources;this.json=json;
    }
    private record Binding(long owner,Long segment,Long revision,long video,long start,long end,int maximum,List<String> kinds,
        List<ReviewDraftSourceMapper.Source> sources,String version,String draftVersion){}
    public ReviewQuestions.Observation read(long owner,ReviewQuestions.Request request) {
        var user=owner>0?users.selectById(owner):null;
        if(user==null || !Boolean.TRUE.equals(user.getEnabled()))throw fail(HttpStatus.UNAUTHORIZED,"SESSION_INVALID");
        if(request==null)throw new IllegalArgumentException();
        long maximum=request.maxQuestions()==null?3:request.maxQuestions();if(maximum<1 || maximum>5)throw new IllegalArgumentException();
        var kinds=kinds(request.kinds());Long segmentId=request.segmentId(),revision=null;long video,start,end;
        if(segmentId!=null) {
            if(segmentId<1 || request.fragmentId()!=null || request.startMs()!=null || request.endMs()!=null)throw new IllegalArgumentException();
            var row=segments.get(owner,segmentId);if(row==null)throw fail(HttpStatus.NOT_FOUND,"REVIEW_SEGMENT_UNAVAILABLE");
            video=row.fragmentId();start=row.startMs();end=row.endMs();revision=row.revision();
        } else {
            if(request.fragmentId()==null || request.fragmentId()<1 || request.startMs()==null || request.endMs()==null)throw new IllegalArgumentException();
            video=request.fragmentId();start=request.startMs();end=request.endMs();
        }
        if(start<0 || end<=start)throw new IllegalArgumentException();
        var duration=ranges.duration(owner,video);
        if(duration==null || duration<=0)throw fail(HttpStatus.NOT_FOUND,"REVIEW_VIDEO_UNAVAILABLE");
        if(end>duration)throw new IllegalArgumentException();
        var rows=sources.current(owner,video,start,end).stream().filter(s->s.text()!=null && !s.text().isBlank() && s.text().indexOf(0)<0).toList();
        if(rows.isEmpty())throw fail(HttpStatus.CONFLICT,"REVIEW_EVIDENCE_UNAVAILABLE");
        new ReviewDrafts(json).request(rows.stream().map(ReviewDraftSourceMapper.Source::sample).toList());
        var binding=new Binding(owner,segmentId,revision,video,start,end,(int)maximum,kinds,rows,ReviewQuestions.VERSION,ReviewDrafts.VERSION);
        var context=new ReviewQuestions.Context(owner,segmentId,revision,video,start,end,(int)maximum,kinds,rows,fingerprint(binding),ReviewQuestions.VERSION,ReviewDrafts.VERSION);
        return new ReviewQuestions.Observation(context,new ReviewQuestions.View(ReviewQuestions.VERSION,segmentId,video,start,end,(int)maximum,kinds,rows,
            ReviewDraftPreviewService.SCOPE,true,true,true,"NOT_ASSESSED",false,false));
    }
    public boolean current(long owner,ReviewQuestions.Context context) {
        if(context==null || context.owner()!=owner || !ReviewQuestions.VERSION.equals(context.version()) || !ReviewDrafts.VERSION.equals(context.draftVersion()))return false;
        var request=context.segmentId()==null?new ReviewQuestions.Request(null,context.fragmentId(),context.startMs(),context.endMs(),(long)context.maxQuestions(),context.kinds())
            :new ReviewQuestions.Request(context.segmentId(),null,null,null,(long)context.maxQuestions(),context.kinds());
        return read(owner,request).context().equals(context);
    }
    public ReviewDrafts.Batch parse(ReviewQuestions.Context context,String raw) {
        if(!ReviewQuestions.VERSION.equals(context.version()) || !ReviewDrafts.VERSION.equals(context.draftVersion()))throw new IllegalArgumentException();
        var batch=new ReviewDrafts(json).parse(raw,context.sources().stream().map(ReviewDraftSourceMapper.Source::sample).toList());
        if(batch.items().size()>context.maxQuestions() || batch.items().stream().anyMatch(d->!context.kinds().contains(d.kind().name())))throw new IllegalArgumentException();
        return batch;
    }
    public String instructions(ReviewQuestions.Context context) {
        var request=new ReviewDrafts(json).request(context.sources().stream().map(ReviewDraftSourceMapper.Source::sample).toList());
        return ((SystemMessage)request.messages().getFirst()).text()+"\nCHAT_REVIEW_QUESTIONS_V1：本轮最终仅返回上述items对象JSON，不附Markdown或解释、不创建卡片。最多"+context.maxQuestions()+"题，kind仅允许"+context.kinds()+"。只引用generateReviewQuestions返回的sources。服务器会严格校验逐字引文并展示确认面板。";
    }
    public String canonical(ReviewQuestions.Context context,String raw) {
        parse(context,raw);
        try{return json.writeValueAsString(json.readTree(raw));}catch(Exception invalid){throw new IllegalArgumentException();}
    }
    private List<String> kinds(List<String> input) {
        if(input==null)return Arrays.stream(ReviewDrafts.Kind.values()).map(Enum::name).toList();
        if(input.isEmpty() || input.size()>6 || new HashSet<>(input).size()!=input.size())throw new IllegalArgumentException();
        var result=EnumSet.noneOf(ReviewDrafts.Kind.class);for(String kind:input)result.add(ReviewDrafts.Kind.valueOf(kind));
        return result.stream().map(Enum::name).toList();
    }
    private String fingerprint(Object input) {
        try{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(json.writeValueAsString(input).getBytes(StandardCharsets.UTF_8)));}
        catch(Exception failure){throw new IllegalStateException("Review context encoding failed");}
    }
    private static ApiException fail(HttpStatus status,String code){return new ApiException(status,code,"请核对当前账号、视频范围和出题原文依据");}
}
