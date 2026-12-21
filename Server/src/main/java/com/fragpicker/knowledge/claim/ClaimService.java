package com.fragpicker.knowledge.claim;

import com.fasterxml.jackson.databind.JsonNode;
import com.fragpicker.common.api.ApiException;
import java.time.LocalDateTime;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;

@Service
@Profile("database")
@Transactional(isolation=Isolation.READ_COMMITTED,timeout=10)
public class ClaimService {
    public record Create(Long fragmentId,ClaimContent content,String note){@Override public String toString(){return "CreateClaim[REDACTED]";}}
    public record Edit(Long expectedRevision,String topic,String conclusion,List<String> conditions,List<String> examples,String note,boolean reviewedByUser,boolean hidden){@Override public String toString(){return "EditClaim[REDACTED]";}}
    public record Revision(Long expectedRevision){}
    public record Evidence(String sourceKind,long sourceOrdinal,long startMs,long endMs,String quote,String snapshot,boolean truncated,String status,Long frameAtMs,String timeStatus){@Override public String toString(){return "ClaimEvidence[REDACTED]";}}
    public record View(long id,long fragmentId,long segmentId,String title,String author,ClaimContent content,ClaimContent original,String note,
        Evidence evidence,String origin,String extractionModel,String extractionVersion,boolean userModified,boolean reviewedByUser,boolean hidden,
        long revision,LocalDateTime createdAt,LocalDateTime updatedAt,String supportStatus){@Override public String toString(){return "ClaimView[id="+id+"]";}}
    public record Page(List<View> items,Long nextAfter,boolean automaticExtractionEnabled,boolean notExhaustive,JsonNode lastSampledRun,LocalDateTime lastSampledAt,int excludedRanges){}
    public record Created(View claim,boolean reused){}
    private final ClaimMapper data;private final ClaimStore store;private final boolean automatic;
    public ClaimService(ClaimMapper data,ClaimStore store,@Value("${fragpicker.knowledge.claims.extract-with-enrichment:false}")boolean automatic){this.data=data;this.store=store;this.automatic=automatic;}
    private static ApiException error(HttpStatus status,String code){return new ApiException(status,code,"请刷新观点并核对原文、时间来源和版本");}
    private static ApiException invalid(){return error(HttpStatus.BAD_REQUEST,"INVALID_CLAIM");}
    private void owner(long owner){if(!store.lockOwner(owner))throw error(HttpStatus.UNAUTHORIZED,"SESSION_INVALID");}
    private ClaimMapper.Video video(long owner,long id){var row=id>0?data.video(owner,id):null;if(row==null)throw error(HttpStatus.NOT_FOUND,"CLAIM_SOURCE_NOT_FOUND");return row;}
    private ClaimMapper.Row row(long owner,long id){var row=id>0?data.get(owner,id):null;if(row==null)throw error(HttpStatus.NOT_FOUND,"CLAIM_NOT_FOUND");return row;}
    private static String note(String value){if(value==null)return "";String s=value.strip();if(s.codePointCount(0,s.length())>1000 || s.indexOf(0)>=0)throw invalid();return s;}
    private static void revision(ClaimMapper.Row row,Long expected){if(expected==null || expected<1)throw invalid();if(expected!=row.revision())throw error(HttpStatus.CONFLICT,"CLAIM_CHANGED");}
    private ClaimMapper.Source source(long owner,long video,ClaimContent content){
        var source=data.sourceWindow(owner,video,content.sourceKind(),content.sourceOrdinal(),content.quote());
        if(source==null || source.text()==null || !source.text().contains(content.quote()))throw error(HttpStatus.CONFLICT,"CLAIM_EVIDENCE_CHANGED");return source;
    }
    private View view(ClaimMapper.Row row){
        var video=video(row.userId(),row.fragmentId());var source=data.sourceWindow(row.userId(),row.fragmentId(),row.sourceKind(),row.sourceOrdinal(),row.evidenceQuote());
        return new View(row.id(),row.fragmentId(),row.segmentId(),video.title(),video.author(),store.decode(row.fieldsJson()),store.decode(row.originalJson()),row.note(),
            new Evidence(row.sourceKind(),row.sourceOrdinal(),row.startMs(),row.endMs(),row.evidenceQuote(),row.evidenceText(),row.truncated(),store.current(row,source)?"CURRENT":"STALE",
                row.sourceKind().equals("OCR")?row.startMs():null,video.durationMs()==null || video.durationMs()<=0?"DURATION_UNKNOWN":row.startMs()>=video.durationMs() || row.endMs()>video.durationMs()?"OUT_OF_RANGE":"WITHIN_DURATION"),row.origin(),row.extractionModel(),row.extractionVersion(),row.userModified(),row.reviewed(),row.hidden(),row.revision(),row.createdAt(),row.updatedAt(),"NOT_ASSESSED");
    }
    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    public View get(long owner,long id){return view(row(owner,id));}
    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    public Page page(long owner,Long fragment,String query,long after,int limit,boolean includeHidden){
        if(owner<1 || after<0 || limit<1 || limit>50 || query!=null && (query.codePointCount(0,query.length())>160 || query.codePoints().anyMatch(Character::isISOControl)))throw invalid();
        var video=fragment==null?null:video(owner,fragment);String filter=query==null || query.isBlank()?null:query.strip();
        var rows=data.page(owner,fragment,filter,after,limit+1,includeHidden);boolean more=rows.size()>limit;var items=rows.stream().limit(limit).map(this::view).toList();
        return new Page(items,more?items.getLast().id():null,automatic,true,video==null?null:store.metadata(video.extractionJson()),video==null?null:video.extractedAt(),video==null?0:data.exclusions(owner,fragment));
    }
    public Created create(long owner,Create input){
        if(input==null || input.fragmentId()==null || input.content()==null)throw invalid();owner(owner);video(owner,input.fragmentId());String note=note(input.note());var c=input.content();var source=source(owner,input.fragmentId(),c);
        String key=store.key(c);var prior=data.byKey(owner,input.fragmentId(),key);
        if(prior!=null){if(!note.isEmpty() && !note.equals(prior.note()))throw error(HttpStatus.CONFLICT,"CLAIM_ALREADY_EXISTS");return new Created(view(prior),true);}
        data.allow(owner,input.fragmentId(),source.startMs(),ClaimStore.rangeEnd(source));long segment=store.unit(owner,input.fragmentId(),source,"USER");
        data.insert(owner,input.fragmentId(),segment,key,store.encode(c),note,c.quote(),source,"USER",null,true);return new Created(view(row(owner,data.inserted())),false);
    }
    public View edit(long owner,long id,Edit input){
        if(input==null)throw invalid();owner(owner);var row=row(owner,id);revision(row,input.expectedRevision());
        ClaimContent next;try{next=new ClaimContent(input.topic(),input.conclusion(),input.conditions(),input.examples(),row.sourceKind(),row.sourceOrdinal(),row.evidenceQuote());}catch(IllegalArgumentException e){throw invalid();}
        if(input.reviewedByUser() && !store.current(row,data.sourceWindow(owner,row.fragmentId(),row.sourceKind(),row.sourceOrdinal(),row.evidenceQuote())))throw error(HttpStatus.CONFLICT,"CLAIM_EVIDENCE_CHANGED");
        if(data.edit(owner,id,row.revision(),store.encode(next),note(input.note()),input.reviewedByUser(),input.hidden())!=1)throw new IllegalStateException("Claim edit lost");return view(row(owner,id));
    }
    public View hide(long owner,long id,Revision input){owner(owner);var row=row(owner,id);revision(row,input==null?null:input.expectedRevision());
        if(data.edit(owner,id,row.revision(),row.fieldsJson(),row.note(),row.reviewed(),true)!=1)throw new IllegalStateException("Claim hide lost");return view(row(owner,id));}
    public View revalidate(long owner,long id,Revision input){owner(owner);var row=row(owner,id);revision(row,input==null?null:input.expectedRevision());
        var source=source(owner,row.fragmentId(),store.decode(row.fieldsJson()));data.allow(owner,row.fragmentId(),source.startMs(),ClaimStore.rangeEnd(source));
        long segment=store.unit(owner,row.fragmentId(),source,row.origin().equals("AI")?"AI_CLAIM":"USER");
        if(data.revalidate(owner,id,row.revision(),segment,source)!=1)throw new IllegalStateException("Claim evidence update lost");return view(row(owner,id));}
}
