package com.fragpicker.review;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fragpicker.common.api.ApiException;
import com.fragpicker.knowledge.segment.SegmentMapper;
import com.fragpicker.user.UserAccountMapper;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;

/** Read-only preparation, not feedback execution. No provider, usage admission, grading, or persistence. */
@Service
@Profile("database")
public class FeynmanPreviewService {
    public record Snapshot(long owner,long segmentId,long fragmentId,long segmentRevision,long startMs,long endMs,
                           String version,String selectionVersion,String learnerText,List<ReviewDraftSourceMapper.Source> sources){
        public Snapshot{sources=List.copyOf(sources);}
        @Override public String toString(){return "FeynmanSnapshot[REDACTED]";}
    }
    public record Preview(long segmentId,long fragmentId,long segmentRevision,long startMs,long endMs,
                          String version,String evidenceScope,List<ReviewDraftSourceMapper.Source> sources,
                          int learnerCodePoints,String inputFingerprint,boolean notExhaustive,boolean confirmationRequired,
                          boolean reviewRequired,String evidenceValidation,boolean generationAvailable,String unavailableReason,
                          com.fragpicker.usage.UsageLedgerService.BudgetView budget){
        public Preview{sources=List.copyOf(sources);}
        @Override public String toString(){return "FeynmanPreview[segment="+segmentId+"]";}
    }
    private final SegmentMapper segments;private final ReviewDraftSourceMapper evidence;private final UserAccountMapper users;private final ObjectMapper json;
    private final FeynmanGenerationSettings settings;private final com.fragpicker.usage.UsageLedgerService usage;
    public FeynmanPreviewService(SegmentMapper segments,ReviewDraftSourceMapper evidence,UserAccountMapper users,ObjectMapper json,FeynmanGenerationSettings settings,com.fragpicker.usage.UsageLedgerService usage){this.segments=segments;this.evidence=evidence;this.users=users;this.json=json;this.settings=settings;this.usage=usage;}
    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ,noRollbackFor=ApiException.class)
    public Preview preview(long owner,long segmentId,String explanation){
        var account=owner>0?users.selectById(owner):null;
        if(account==null || !Boolean.TRUE.equals(account.getEnabled()))throw fail(HttpStatus.UNAUTHORIZED,"SESSION_INVALID","请重新登录");
        if(segmentId<1)throw fail(HttpStatus.BAD_REQUEST,"INVALID_FEYNMAN_SEGMENT","请选择有效知识片段");
        String text;
        try{text=FeynmanFeedback.learner(explanation);}catch(IllegalArgumentException e){throw fail(HttpStatus.BAD_REQUEST,"INVALID_FEYNMAN_EXPLANATION","请填写1到4000字的有效复述文字");}
        var segment=segments.get(owner,segmentId);
        if(segment==null)throw fail(HttpStatus.NOT_FOUND,"FEYNMAN_SEGMENT_UNAVAILABLE","知识片段不可用");
        var rows=evidence.current(owner,segment.fragmentId(),segment.startMs(),segment.endMs());
        // Validate before exposing an apparently usable preview, including invalid Unicode/control characters.
        try{new FeynmanFeedback(json).request(text,rows.stream().map(ReviewDraftSourceMapper.Source::sample).toList());}catch(IllegalArgumentException e){throw fail(HttpStatus.CONFLICT,"FEYNMAN_EVIDENCE_UNAVAILABLE","当前片段没有有效原文或OCR依据，请回看或补充资料");}
        var snapshot=new Snapshot(owner,segment.id(),segment.fragmentId(),segment.revision(),segment.startMs(),segment.endMs(),FeynmanFeedback.VERSION,ReviewDraftPreviewService.SCOPE,text,rows);
        var budget=usage.budget(owner);boolean available=settings.enabled() && budget.currentQuote().providerEnabled();
        return new Preview(segment.id(),segment.fragmentId(),segment.revision(),segment.startMs(),segment.endMs(),FeynmanFeedback.VERSION,
            ReviewDraftPreviewService.SCOPE,rows,text.codePointCount(0,text.length()),fingerprint(snapshot),true,true,true,
            "NOT_ASSESSED",available,!settings.enabled()?"FEYNMAN_GENERATION_DISABLED":available?null:"FEYNMAN_PROVIDER_DISABLED",budget);
    }
    String fingerprint(Snapshot snapshot){
        try{return HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(json.writeValueAsString(snapshot).getBytes(StandardCharsets.UTF_8)));}
        catch(java.security.NoSuchAlgorithmException | com.fasterxml.jackson.core.JsonProcessingException e){throw new IllegalStateException("Feynman input fingerprint failed");}
    }
    private static ApiException fail(HttpStatus status,String code,String message){return new ApiException(status,code,message);}
}
