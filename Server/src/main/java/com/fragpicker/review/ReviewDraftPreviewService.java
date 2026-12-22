package com.fragpicker.review;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fragpicker.common.api.ApiException;
import com.fragpicker.knowledge.segment.*;
import com.fragpicker.usage.UsageLedgerService;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;

/** Authoritative current owned evidence, never client/model-supplied samples. No model invocation. */
@Service
@Profile("database")
public class ReviewDraftPreviewService {
    public static final String SCOPE="CURRENT_RANGE_FIRST_6_TRANSCRIPT_6_OCR_500_CHARS";
    public record Snapshot(long owner,long segmentId,long fragmentId,long segmentRevision,long startMs,long endMs,
                           String draftVersion,String selectionVersion,List<ReviewDraftSourceMapper.Source> sources){}
    public record Preview(long segmentId,long fragmentId,long segmentRevision,long startMs,long endMs,
        List<ReviewDraftSourceMapper.Source> sources,String inputFingerprint,String draftVersion,String evidenceScope,
        boolean notExhaustive,boolean confirmationRequired,boolean reviewRequired,String semanticSupport,UsageLedgerService.BudgetView budget){
        @Override public String toString(){return "ReviewDraftPreview[segment="+segmentId+"]";}
    }
    private final SegmentMapper segments;
    private final ReviewDraftSourceMapper sources;
    private final UsageLedgerService usage;
    private final ObjectMapper json;
    public ReviewDraftPreviewService(SegmentMapper segments,ReviewDraftSourceMapper sources,UsageLedgerService usage,ObjectMapper json){this.segments=segments;this.sources=sources;this.usage=usage;this.json=json;}
    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ,noRollbackFor=ApiException.class)
    public Preview preview(long owner,long id){
        if(id<1)throw new ApiException(HttpStatus.BAD_REQUEST,"INVALID_REVIEW_SEGMENT","请选择有效知识片段");
        var segment=segments.get(owner,id);
        if(segment==null)throw new ApiException(HttpStatus.NOT_FOUND,"REVIEW_SEGMENT_UNAVAILABLE","知识片段不可用");
        var rows=sources.current(owner,segment.fragmentId(),segment.startMs(),segment.endMs()).stream()
            .filter(s->s.text()!=null && !s.text().isBlank() && s.text().indexOf(0)<0).toList();
        if(rows.isEmpty())throw new ApiException(HttpStatus.CONFLICT,"REVIEW_EVIDENCE_UNAVAILABLE","当前片段没有可用于出题的原文或OCR依据");
        new ReviewDrafts(json).request(rows.stream().map(ReviewDraftSourceMapper.Source::sample).toList());
        var snapshot=new Snapshot(owner,id,segment.fragmentId(),segment.revision(),segment.startMs(),segment.endMs(),ReviewDrafts.VERSION,SCOPE,rows);
        return new Preview(id,segment.fragmentId(),segment.revision(),segment.startMs(),segment.endMs(),rows,fingerprint(snapshot),ReviewDrafts.VERSION,SCOPE,true,true,true,"NOT_ASSESSED",usage.budget(owner));
    }
    private String fingerprint(Snapshot snapshot){
        try{return HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(json.writeValueAsString(snapshot).getBytes(StandardCharsets.UTF_8)));}
        catch(java.security.NoSuchAlgorithmException | com.fasterxml.jackson.core.JsonProcessingException e){throw new IllegalStateException("Review input fingerprint failed");}
    }
}
