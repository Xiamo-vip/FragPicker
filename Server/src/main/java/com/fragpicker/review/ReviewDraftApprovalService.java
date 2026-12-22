package com.fragpicker.review;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
import com.fragpicker.common.api.ApiException;
import com.fragpicker.user.UserAccountMapper;
import java.util.*;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;

/** Explicit per-card human approval only; no model calls and no background card creation. */
@Service
@Profile("database")
public class ReviewDraftApprovalService {
    public record Approval(String requestId,@JsonDeserialize(using=ReviewCardService.ExactLong.class)Long jobRevision,
        @JsonDeserialize(using=ReviewCardService.ExactLong.class)Long draftIndex,
        @JsonDeserialize(using=ReviewGenerationJobController.ExactBoolean.class)Boolean confirmed,JsonNode editedDraft){}
    private record Payload(long jobId,long revision,long index,JsonNode editedDraft){}
    private final UserAccountMapper users;private final ReviewGenerationMapper jobs;private final ReviewCardMapper cardData;
    private final ReviewCardService cards;private final ReviewDraftPreviewService previews;private final ObjectMapper json;
    public ReviewDraftApprovalService(UserAccountMapper users,ReviewGenerationMapper jobs,ReviewCardMapper cardData,ReviewCardService cards,ReviewDraftPreviewService previews,ObjectMapper json){this.users=users;this.jobs=jobs;this.cardData=cardData;this.cards=cards;this.previews=previews;this.json=json;}
    @Transactional(isolation=Isolation.READ_COMMITTED)
    public ReviewCardService.Created approve(long owner,long jobId,Approval input){
        if(jobId<1 || input==null || !Boolean.TRUE.equals(input.confirmed()) || input.jobRevision()==null || input.jobRevision()<1 || input.draftIndex()==null || input.draftIndex()<0 || input.draftIndex()>4)throw fail(HttpStatus.BAD_REQUEST,"INVALID_REVIEW_APPROVAL");
        String key=input.requestId();if(key==null || !key.matches("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}"))throw fail(HttpStatus.BAD_REQUEST,"INVALID_IDEMPOTENCY_KEY");key=UUID.fromString(key).toString();
        var user=users.lockById(owner);if(user==null || !Boolean.TRUE.equals(user.getEnabled()))throw fail(HttpStatus.UNAUTHORIZED,"SESSION_INVALID");
        String payload=encode(new Payload(jobId,input.jobRevision(),input.draftIndex(),input.editedDraft()));
        var prior=cardData.byRequest(owner,key);
        if(prior!=null){
            if(prior.deleted())throw fail(HttpStatus.CONFLICT,"REVIEW_CARD_DELETED");
            try{if(!json.readTree(payload).equals(json.readTree(prior.creationPayload())))throw fail(HttpStatus.CONFLICT,"REVIEW_CARD_CHANGED");}catch(com.fasterxml.jackson.core.JsonProcessingException e){throw new IllegalStateException("Review approval payload invalid");}
            return new ReviewCardService.Created(cards.get(owner,prior.id()),true);
        }
        var job=jobs.lock(owner,jobId);if(job==null)throw fail(HttpStatus.NOT_FOUND,"REVIEW_JOB_UNAVAILABLE");
        if(!job.state().equals("SUCCEEDED") || !job.callState().equals("RESPONSE_SAVED") || job.revision()!=input.jobRevision() || !ReviewDrafts.VERSION.equals(job.algorithmVersion()))throw fail(HttpStatus.CONFLICT,"REVIEW_JOB_CHANGED");
        var preview=previews.preview(owner,job.segmentId());if(!preview.inputFingerprint().equals(job.inputHash()))throw fail(HttpStatus.CONFLICT,"REVIEW_PREVIEW_CHANGED");
        var samples=preview.sources().stream().map(ReviewDraftSourceMapper.Source::sample).toList();var parser=new ReviewDrafts(json);
        ReviewDrafts.Draft original;
        try{var batch=parser.parse(job.responseText(),samples);if(input.draftIndex()>=batch.items().size())throw fail(HttpStatus.BAD_REQUEST,"INVALID_REVIEW_APPROVAL");original=batch.items().get(input.draftIndex().intValue());}
        catch(IllegalArgumentException e){throw fail(HttpStatus.CONFLICT,"REVIEW_RESPONSE_INVALID");}
        var selected=original;
        if(input.editedDraft()!=null && !input.editedDraft().isNull()){
            try{var root=json.createObjectNode();root.putArray("items").add(input.editedDraft());selected=parser.parse(json.writeValueAsString(root),samples).items().getFirst();}
            catch(IllegalArgumentException | com.fasterxml.jackson.core.JsonProcessingException e){throw fail(HttpStatus.BAD_REQUEST,"INVALID_REVIEW_DRAFT");}
            if(selected.sourceIndex()!=original.sourceIndex())throw fail(HttpStatus.BAD_REQUEST,"REVIEW_DRAFT_SOURCE_CHANGED");
        }
        return cards.createApproved(owner,job.segmentId(),key,payload,selected,jobId,input.draftIndex().intValue());
    }
    private String encode(Object value){try{return json.writeValueAsString(value);}catch(com.fasterxml.jackson.core.JsonProcessingException e){throw new IllegalStateException("Review approval encoding failed");}}
    private static ApiException fail(HttpStatus status,String code){return new ApiException(status,code,"请核对本人最新出题草稿、来源及保存确认");}
}
