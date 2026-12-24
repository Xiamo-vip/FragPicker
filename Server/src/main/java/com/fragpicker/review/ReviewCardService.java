package com.fragpicker.review;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.DeserializationContext;
import com.fasterxml.jackson.databind.JsonDeserializer;
import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fragpicker.common.api.ApiException;
import com.fragpicker.knowledge.segment.SegmentMapper;
import com.fragpicker.user.UserAccountMapper;
import java.time.LocalDateTime;
import java.util.*;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;

@Service
@Profile("database")
public class ReviewCardService {
    public static class ExactLong extends JsonDeserializer<Long> {
        @Override public Long deserialize(JsonParser p,DeserializationContext context) throws java.io.IOException {
            var node=p.getCodec().readTree(p);
            if(!(node instanceof com.fasterxml.jackson.databind.JsonNode n) || !n.isIntegralNumber() || !n.canConvertToLong())
                return (Long)context.handleUnexpectedToken(Long.class,p);
            return n.longValue();
        }
    }
    public record Create(@JsonDeserialize(using=ExactLong.class) Long segmentId,String requestId,String question,String answer){
        @Override public String toString(){return "ReviewCardCreate[REDACTED]";}
    }
    public record Edit(@JsonDeserialize(using=ExactLong.class) Long revision,String question,String answer){
        @Override public String toString(){return "ReviewCardEdit[REDACTED]";}
    }
    public record Card(long id,long fragmentId,long segmentId,long startMs,long endMs,String question,String answer,
                       long revision,String kind,String origin,LocalDateTime createdAt,LocalDateTime updatedAt,Content content){
        @Override public String toString(){return "ReviewCard[id="+id+"]";}
    }
    public record Content(List<String> options,Integer correctIndex,String code,com.fragpicker.knowledge.KnowledgeSample source,String quote,
                          Long generationJobId,int generationDraftIndex,String protocolVersion,Long chatTurnId){
        public Content { options=List.copyOf(options); }
        public Content(List<String> options,Integer correctIndex,String code,com.fragpicker.knowledge.KnowledgeSample source,String quote,
            long generationJobId,int generationDraftIndex,String protocolVersion){this(options,correctIndex,code,source,quote,generationJobId,generationDraftIndex,protocolVersion,null);}
        @Override public String toString(){return "ReviewCardContent[REDACTED]";}
    }
    public record Detail(Card card,List<ReviewCardMapper.Evidence> evidence,String evidenceStatus,String semanticSupport,String evidenceScope){}
    public record Created(Detail detail,boolean reused){}
    public record Page(List<Card> items,Long nextBefore){}
    private record Payload(long segmentId,String question,String answer){}
    private final ReviewCardMapper data;
    private final SegmentMapper segments;
    private final UserAccountMapper users;
    private final ObjectMapper json;
    private final ReviewScheduleMapper schedules;
    private final ReviewCardContentMapper contents;
    public ReviewCardService(ReviewCardMapper data,SegmentMapper segments,UserAccountMapper users,ObjectMapper json,ReviewScheduleMapper schedules,ReviewCardContentMapper contents){
        this.data=data;this.segments=segments;this.users=users;this.json=json;this.schedules=schedules;this.contents=contents;
    }
    @Transactional
    public Created create(long owner,Create input){
        if(input==null || input.segmentId()==null || input.segmentId()<1)throw invalid();
        String request=request(input.requestId()),question=text(input.question(),500),answer=text(input.answer(),2000);
        lockOwner(owner);
        String payload=encode(new Payload(input.segmentId(),question,answer));
        var prior=data.byRequest(owner,request);
        if(prior!=null){
            if(prior.deleted())throw new ApiException(HttpStatus.CONFLICT,"REVIEW_CARD_DELETED","卡片已删除，请使用新的请求标识主动创建");
            if(!samePayload(payload,prior.creationPayload()))throw conflict();
            return new Created(detail(owner,prior),true);
        }
        var segment=segments.get(owner,input.segmentId());
        if(segment==null)throw missing();
        data.insert(owner,segment.fragmentId(),segment.id(),request,payload,question,answer);
        var row=data.byRequest(owner,request);
        data.snapshotTranscript(owner,row.id(),row.fragmentId(),row.startMs(),row.endMs());
        data.snapshotOcr(owner,row.id(),row.fragmentId(),row.startMs(),row.endMs());
        return new Created(detail(owner,row),false);
    }
    /** Called only after explicit owner-scoped draft approval, within the same transaction. */
    @Transactional
    public Created createApproved(long owner,long segmentId,String requestId,String payload,ReviewDrafts.Draft draft,long jobId,int draftIndex){
        return createTyped(owner,segmentId,requestId,payload,draft,jobId,null,draftIndex);
    }
    @Transactional
    public Created createChatApproved(long owner,long segmentId,String requestId,String payload,ReviewDrafts.Draft draft,long turnId,int draftIndex){
        return createTyped(owner,segmentId,requestId,payload,draft,null,turnId,draftIndex);
    }
    private Created createTyped(long owner,long segmentId,String requestId,String payload,ReviewDrafts.Draft draft,Long jobId,Long turnId,int draftIndex){
        lockOwner(owner);var segment=segments.get(owner,segmentId);if(segment==null)throw missing();
        data.insert(owner,segment.fragmentId(),segmentId,requestId,payload,draft.question(),draft.answer());
        var row=data.byRequest(owner,requestId);
        var content=new Content(draft.options(),draft.correctIndex(),draft.code(),draft.source(),draft.quote(),jobId,draftIndex,ReviewDrafts.VERSION,turnId);
        try{contents.insert(owner,row.id(),draft.kind().name(),json.writeValueAsString(content));}catch(JsonProcessingException e){throw new IllegalStateException("Review content encoding failed");}
        data.snapshotTranscript(owner,row.id(),row.fragmentId(),row.startMs(),row.endMs());data.snapshotOcr(owner,row.id(),row.fragmentId(),row.startMs(),row.endMs());
        return new Created(detail(owner,data.get(owner,row.id())),false);
    }
    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    public Detail get(long owner,long id){return detail(owner,existing(owner,id));}
    @Transactional(readOnly=true)
    public Page page(long owner,Long segment,Long before,int limit){
        if((segment!=null && segment<1) || (before!=null && before<1) || limit<1 || limit>50)throw invalid();
        var rows=data.page(owner,segment,before,limit+1);
        boolean more=rows.size()>limit;
        return new Page(rows.stream().limit(limit).map(this::card).toList(),more?rows.get(limit-1).id():null);
    }
    @Transactional
    public Detail edit(long owner,long id,Edit input){
        if(input==null)throw invalid();revision(input.revision());
        String question=text(input.question(),500),answer=text(input.answer(),2000);
        lockOwner(owner);var existing=existing(owner,id);
        Content changedContent=null;
        if(existing.contentJson()!=null){
            var content=content(existing);
            if(existing.kind().equals("MULTIPLE_CHOICE")){
                int correct=content.options().indexOf(answer);if(correct<0)throw invalid();
                content=new Content(content.options(),correct,content.code(),content.source(),content.quote(),content.generationJobId(),content.generationDraftIndex(),content.protocolVersion(),content.chatTurnId());
            }
            changedContent=content;var node=json.createObjectNode().put("kind",existing.kind()).put("question",question).put("answer",answer).put("sourceIndex",0).put("quote",content.quote());
            node.set("options",json.valueToTree(content.options()));node.set("correctIndex",json.valueToTree(content.correctIndex()));node.set("code",json.valueToTree(content.code()));
            try{var root=json.createObjectNode();root.putArray("items").add(node);new ReviewDrafts(json).parse(json.writeValueAsString(root),List.of(content.source()));}
            catch(IllegalArgumentException | JsonProcessingException e){throw invalid();}
        }
        if(data.edit(owner,id,input.revision(),question,answer)!=1)throw conflict();
        if(changedContent!=null){try{if(contents.update(owner,id,json.writeValueAsString(changedContent))!=1)throw new IllegalStateException("Review content update lost");}catch(JsonProcessingException e){throw new IllegalStateException("Review content encoding failed");}}
        schedules.deleteState(owner,id);
        return detail(owner,existing(owner,id));
    }
    @Transactional
    public void remove(long owner,long id,Long revision){
        revision(revision);lockOwner(owner);if(id<1)throw invalid();
        var row=data.get(owner,id);if(row==null)throw missing();
        if(row.deleted())return;
        if(data.remove(owner,id,revision)!=1)throw conflict();
        data.removeEvidence(owner,id);contents.remove(owner,id);
        schedules.deleteEvents(owner,id);schedules.deleteState(owner,id);
    }
    private ReviewCardMapper.Row existing(long owner,long id){
        if(id<1)throw invalid();var row=data.get(owner,id);if(row==null || row.deleted())throw missing();return row;
    }
    private Detail detail(long owner,ReviewCardMapper.Row row){
        var evidence=data.evidence(owner,row.id());
        String status=evidence.isEmpty()?"NO_EVIDENCE":evidence.stream().allMatch(ReviewCardMapper.Evidence::current)?"CURRENT":"STALE";
        var typed=content(row);
        if(typed!=null && evidence.stream().noneMatch(e->e.sourceKind().equals(typed.source().sourceKind()) && e.sourceOrdinal()==typed.source().sourceOrdinal()
            && e.excerpt().contains(typed.quote())))status="STALE";
        return new Detail(card(row),evidence,status,"NOT_ASSESSED","SNAPSHOT_MAX_32_TRANSCRIPT_60_OCR");
    }
    Card card(ReviewCardMapper.Row r){return new Card(r.id(),r.fragmentId(),r.segmentId(),r.startMs(),r.endMs(),r.question(),r.answer(),r.revision(),r.kind(),r.contentJson()==null?"USER":"AI_REVIEWED",r.createdAt(),r.updatedAt(),content(r));}
    private Content content(ReviewCardMapper.Row row){
        if(row.contentJson()==null)return null;
        try{return json.readValue(row.contentJson(),Content.class);}catch(JsonProcessingException e){throw new IllegalStateException("Review card content invalid");}
    }
    private void lockOwner(long owner){
        var user=owner>0?users.lockById(owner):null;
        if(user==null || !Boolean.TRUE.equals(user.getEnabled()))throw new ApiException(HttpStatus.UNAUTHORIZED,"SESSION_INVALID","请重新登录");
    }
    private String encode(Payload value){try{return json.writeValueAsString(value);}catch(JsonProcessingException e){throw new IllegalStateException("Review payload encoding failed");}}
    private boolean samePayload(String a,String b){try{return json.readTree(a).equals(json.readTree(b));}catch(JsonProcessingException e){throw new IllegalStateException("Review payload decoding failed");}}
    private static void revision(Long value){if(value==null || value<1 || value==Long.MAX_VALUE)throw invalid();}
    private static String request(String value){
        if(value==null || !value.matches("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}"))throw invalid();
        return UUID.fromString(value).toString();
    }
    static String text(String value,int limit){
        if(value==null)throw invalid();String s=value.strip();
        if(s.isEmpty() || s.codePointCount(0,s.length())>limit || s.indexOf(0)>=0)throw invalid();
        for(int i=0;i<s.length();i++){
            char c=s.charAt(i);
            if(Character.isHighSurrogate(c)){if(++i>=s.length() || !Character.isLowSurrogate(s.charAt(i)))throw invalid();}
            else if(Character.isLowSurrogate(c))throw invalid();
        }
        return s;
    }
    private static ApiException invalid(){return new ApiException(HttpStatus.BAD_REQUEST,"INVALID_REVIEW_CARD","请检查卡片、请求标识与版本，问题限500字，答案限2000字");}
    private static ApiException missing(){return new ApiException(HttpStatus.NOT_FOUND,"REVIEW_CARD_UNAVAILABLE","卡片或来源片段不可用");}
    private static ApiException conflict(){return new ApiException(HttpStatus.CONFLICT,"REVIEW_CARD_CHANGED","卡片或请求内容已变化，请刷新后重试");}
}
