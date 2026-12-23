package com.fragpicker.learning.action;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fragpicker.common.api.ApiException;
import com.fragpicker.review.ReviewDraftSourceMapper;
import com.fragpicker.usage.UsageLedgerService;
import java.util.*;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;

@Service
@Profile("database")
public class ActionAiPreviewService {
    public static final String SCOPE="MAX_3_TRANSCRIPT_3_OCR_500_CHARS_NOT_EXHAUSTIVE";
    public record Snapshot(long owner,long segmentId,long fragmentId,long segmentRevision,long startMs,long endMs,String version,
                           String selectionVersion,String goal,String sourceFingerprint,List<ReviewDraftSourceMapper.Source> sources){
        public Snapshot{sources=List.copyOf(sources);}
        @Override public String toString(){return "ActionAiSnapshot[REDACTED]";}
    }
    public record Preview(long segmentId,long fragmentId,long segmentRevision,long startMs,long endMs,String version,String evidenceScope,
                          String goal,String sourceFingerprint,List<ReviewDraftSourceMapper.Source> sources,int invalidExcluded,String inputFingerprint,
                          boolean notExhaustive,boolean confirmationRequired,boolean reviewRequired,String evidenceValidation,
                          boolean generationAvailable,String unavailableReason,UsageLedgerService.BudgetView budget){
        public Preview{sources=List.copyOf(sources);}
        @Override public String toString(){return "ActionAiPreview[segment="+segmentId+"]";}
    }
    private final ActionSourceService sources;private final ActionAiSettings settings;private final UsageLedgerService usage;private final ObjectMapper json;
    public ActionAiPreviewService(ActionSourceService sources,ActionAiSettings settings,UsageLedgerService usage,ObjectMapper json){this.sources=sources;this.settings=settings;this.usage=usage;this.json=json;}
    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ,noRollbackFor=ApiException.class)
    public Preview preview(long owner,long segment,String goal){
        var source=sources.preview(owner,segment);String context;
        try{context=ActionModelDrafts.goal(goal);}catch(IllegalArgumentException e){throw new ApiException(HttpStatus.BAD_REQUEST,"INVALID_ACTION_AI_GOAL","练习方向最多1000字");}
        try{new ActionModelDrafts(json).request(context,source.sources().stream().map(ReviewDraftSourceMapper.Source::sample).toList());}
        catch(IllegalArgumentException e){throw new ApiException(HttpStatus.CONFLICT,"ACTION_AI_EVIDENCE_UNAVAILABLE","请核对练习方向及当前片段的原文/OCR依据");}
        var snapshot=new Snapshot(owner,source.segmentId(),source.fragmentId(),source.segmentRevision(),source.startMs(),source.endMs(),ActionModelDrafts.VERSION,SCOPE,context,source.inputFingerprint(),source.sources());
        var budget=usage.budget(owner);boolean available=settings.enabled() && budget.currentQuote().providerEnabled();
        return new Preview(source.segmentId(),source.fragmentId(),source.segmentRevision(),source.startMs(),source.endMs(),ActionModelDrafts.VERSION,SCOPE,context,source.inputFingerprint(),source.sources(),source.invalidExcluded(),fingerprint(snapshot),true,true,true,"NOT_ASSESSED",available,!settings.enabled()?"ACTION_AI_DISABLED":available?null:"ACTION_AI_PROVIDER_DISABLED",budget);
    }
    String fingerprint(Snapshot snapshot){return sources.hash(snapshot);}
}
