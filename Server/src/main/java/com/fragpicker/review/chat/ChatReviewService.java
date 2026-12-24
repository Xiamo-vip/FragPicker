package com.fragpicker.review.chat;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
import com.fragpicker.common.api.ApiException;
import com.fragpicker.knowledge.segment.*;
import com.fragpicker.review.*;
import com.fragpicker.user.UserAccountMapper;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;

@Service
@Profile("database")
public class ChatReviewService {
    public record Item(int index,ReviewDrafts.Draft draft,Long approvedCardId){}
    public record View(String status,String version,Long fragmentId,Long segmentId,Long startMs,Long endMs,String inputFingerprint,
        boolean confirmationRequired,boolean reviewRequired,String semanticSupport,List<Item> items) {
        public View{items=List.copyOf(items);}
        @Override public String toString(){return "ChatReviewView[REDACTED]";}
    }
    public record Confirm(String requestId,@JsonDeserialize(using=ReviewCardService.ExactLong.class)Long draftIndex,String inputFingerprint,
        @JsonDeserialize(using=ReviewGenerationJobController.ExactBoolean.class)Boolean confirmed,JsonNode editedDraft) {
        @Override public String toString(){return "ChatReviewConfirm[REDACTED]";}
    }
    private record Receipt(String version,long session,long turn,long index,String fingerprint,JsonNode edited){}
    private final ChatReviewMapper data;private final ReviewQuestionsReader reader;private final UserAccountMapper users;
    private final ReviewCardMapper cardData;private final ReviewCardService cards;private final SegmentService segments;private final ObjectMapper json;
    private final ReviewQuestionsRangeMapper locks;
    public ChatReviewService(ChatReviewMapper data,ReviewQuestionsReader reader,UserAccountMapper users,ReviewCardMapper cardData,ReviewCardService cards,SegmentService segments,ObjectMapper json,ReviewQuestionsRangeMapper locks) {
        this.data=data;this.reader=reader;this.users=users;this.cardData=cardData;this.cards=cards;this.segments=segments;this.json=json;this.locks=locks;
    }
    /** Invoked inside ChatTurnStore.complete's owner/session-locked transaction, not a model tool. */
    @Transactional(propagation=Propagation.MANDATORY)
    public void persist(long owner,long turn,ReviewQuestions.Payload payload) {
        if(payload==null || !reader.current(owner,payload.context()))throw fail(HttpStatus.CONFLICT,"CHAT_REVIEW_SOURCE_CHANGED");
        String response=reader.canonical(payload.context(),payload.responseJson());
        data.insert(owner,turn,payload.context().fragmentId(),payload.context().segmentId(),ReviewQuestions.VERSION,encode(payload.context()),response);
    }
    public boolean present(long owner,long turn){return data.present(owner,turn)!=null;}
    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    public View get(long owner,long session,long turn) {
        var user=owner>0?users.selectById(owner):null;if(user==null || !Boolean.TRUE.equals(user.getEnabled()))throw fail(HttpStatus.UNAUTHORIZED,"SESSION_INVALID");
        owned(owner,session,turn);var row=data.get(owner,turn);if(row==null)return unavailable("NOT_AVAILABLE");
        ReviewQuestions.Context context;
        try{context=context(owner,row);}catch(RuntimeException invalid){return unavailable("INVALID_RESPONSE");}
        try{if(!reader.current(owner,context))return unavailable("STALE");}
        catch(ApiException e){if(e.status()==HttpStatus.UNAUTHORIZED)throw e;return unavailable("STALE");}
        catch(RuntimeException invalid){return unavailable("UNAVAILABLE");}
        try {
            var batch=reader.parse(context,row.responseJson());var saved=new HashMap<Long,Long>();for(var a:data.approvals(owner,turn))saved.put(a.draftIndex(),a.cardId());
            var items=new ArrayList<Item>();for(int i=0;i<batch.items().size();i++)items.add(new Item(i,batch.items().get(i),saved.get((long)i)));
            return new View("CURRENT",ReviewQuestions.VERSION,context.fragmentId(),context.segmentId(),context.startMs(),context.endMs(),context.fingerprint(),true,true,"NOT_ASSESSED",items);
        } catch(RuntimeException invalid){return unavailable("INVALID_RESPONSE");}
    }
    @Transactional(isolation=Isolation.READ_COMMITTED)
    public ReviewCardService.Created approve(long owner,long session,long turn,Confirm input) {
        if(input==null || !Boolean.TRUE.equals(input.confirmed()) || input.draftIndex()==null || input.draftIndex()<0 || input.draftIndex()>4
            || input.inputFingerprint()==null || !input.inputFingerprint().matches("[a-f0-9]{64}"))throw fail(HttpStatus.BAD_REQUEST,"INVALID_CHAT_REVIEW_APPROVAL");
        String request=input.requestId();if(request==null || !request.matches("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}"))throw fail(HttpStatus.BAD_REQUEST,"INVALID_IDEMPOTENCY_KEY");
        request=UUID.fromString(request).toString();var user=users.lockById(owner);
        if(user==null || !Boolean.TRUE.equals(user.getEnabled()))throw fail(HttpStatus.UNAUTHORIZED,"SESSION_INVALID");
        owned(owner,session,turn);
        String payload=encode(new Receipt(ReviewQuestions.VERSION,session,turn,input.draftIndex(),input.inputFingerprint(),input.editedDraft()));
        var prior=cardData.byRequest(owner,request);
        if(prior!=null) {
            if(prior.deleted())throw fail(HttpStatus.CONFLICT,"REVIEW_CARD_DELETED");
            if(!tree(payload).equals(tree(prior.creationPayload())))throw fail(HttpStatus.CONFLICT,"IDEMPOTENCY_CONFLICT");
            return new ReviewCardService.Created(cards.get(owner,prior.id()),true);
        }
        var row=data.get(owner,turn);if(row==null)throw fail(HttpStatus.NOT_FOUND,"CHAT_REVIEW_UNAVAILABLE");
        var context=context(owner,row);
        if(locks.lockVideo(owner,context.fragmentId())==null)throw fail(HttpStatus.CONFLICT,"CHAT_REVIEW_SOURCE_CHANGED");
        locks.lockTranscript(owner,context.fragmentId());locks.lockVisualJob(owner,context.fragmentId());locks.lockFrames(owner,context.fragmentId());
        if(!context.fingerprint().equals(input.inputFingerprint()) || !reader.current(owner,context))throw fail(HttpStatus.CONFLICT,"CHAT_REVIEW_SOURCE_CHANGED");
        if(data.approved(owner,turn,input.draftIndex())!=null)throw fail(HttpStatus.CONFLICT,"CHAT_REVIEW_ALREADY_APPROVED");
        ReviewDrafts.Draft draft;
        try{var batch=reader.parse(context,row.responseJson());if(input.draftIndex()>=batch.items().size())throw new IllegalArgumentException();draft=batch.items().get(input.draftIndex().intValue());}
        catch(IllegalArgumentException invalid){throw fail(HttpStatus.CONFLICT,"CHAT_REVIEW_RESPONSE_INVALID");}
        if(input.editedDraft()!=null && !input.editedDraft().isNull()) {
            try {
                var root=json.createObjectNode();root.putArray("items").add(input.editedDraft());
                var changed=new ReviewDrafts(json).parse(encode(root),context.sources().stream().map(ReviewDraftSourceMapper.Source::sample).toList()).items().getFirst();
                if(changed.sourceIndex()!=draft.sourceIndex())throw new IllegalArgumentException();draft=changed;
            } catch(IllegalArgumentException invalid){throw fail(HttpStatus.BAD_REQUEST,"INVALID_REVIEW_DRAFT");}
        }
        long segment=context.segmentId()!=null?context.segmentId():segments.save(owner,new SegmentService.Draft(context.fragmentId(),context.startMs(),context.endMs(),null)).id();
        data.bindSegment(owner,turn,segment);var bound=data.get(owner,turn);
        if(bound==null || !Objects.equals(bound.segmentId(),segment))throw fail(HttpStatus.CONFLICT,"CHAT_REVIEW_SOURCE_CHANGED");
        var created=cards.createChatApproved(owner,segment,request,payload,draft,turn,input.draftIndex().intValue());
        if(!"CURRENT".equals(created.detail().evidenceStatus()) || !reader.current(owner,context))throw fail(HttpStatus.CONFLICT,"CHAT_REVIEW_SOURCE_CHANGED");
        data.approve(owner,turn,input.draftIndex(),request,created.detail().card().id(),hash(payload));return created;
    }
    private ReviewQuestions.Context context(long owner,ChatReviewMapper.Row row) {
        try {
            var c=json.readValue(row.contextJson(),ReviewQuestions.Context.class);
            if(c.owner()!=owner || c.fragmentId()!=row.fragmentId() || c.segmentId()!=null && !Objects.equals(c.segmentId(),row.segmentId())
                || !ReviewQuestions.VERSION.equals(c.version()) || !ReviewQuestions.VERSION.equals(row.protocolVersion()))throw new IllegalArgumentException();
            return c;
        }catch(Exception invalid){throw fail(HttpStatus.CONFLICT,"CHAT_REVIEW_RESPONSE_INVALID");}
    }
    private void owned(long owner,long session,long turn){if(data.owned(owner,session,turn)==null)throw fail(HttpStatus.NOT_FOUND,"CHAT_TURN_NOT_FOUND");}
    private View unavailable(String status){return new View(status,ReviewQuestions.VERSION,null,null,null,null,null,true,true,"NOT_ASSESSED",List.of());}
    private String encode(Object value){try{return json.writeValueAsString(value);}catch(Exception invalid){throw new IllegalArgumentException("Invalid chat review payload");}}
    private JsonNode tree(String value){try{return json.readTree(value);}catch(Exception invalid){throw fail(HttpStatus.CONFLICT,"CHAT_REVIEW_RESPONSE_INVALID");}}
    private String hash(String value){try{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));}catch(Exception impossible){throw new IllegalStateException();}}
    private static ApiException fail(HttpStatus status,String code){return new ApiException(status,code,"请核对复习草稿、原文与确认状态；未自动创建或修改卡片");}
}
