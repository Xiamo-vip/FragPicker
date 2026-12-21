package com.fragpicker.knowledge.claim;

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
@Transactional(isolation=Isolation.REPEATABLE_READ,readOnly=true)
public class ClaimRelationService {
    public record Edit(Long expectedRevision,ClaimComparison.Kind kind,String explanation,boolean reviewedByUser,boolean hidden){@Override public String toString(){return "EditClaimRelation[REDACTED]";}}
    public record View(long id,ClaimService.View a,ClaimService.View b,ClaimRelationStore.Basis basisA,ClaimRelationStore.Basis basisB,
        String kind,String explanation,String originalKind,String originalExplanation,String model,String algorithmVersion,String basisStatus,
        boolean userModified,boolean reviewedByUser,boolean hidden,long revision,LocalDateTime createdAt,LocalDateTime updatedAt,String assessmentStatus){@Override public String toString(){return "ClaimComparison[id="+id+"]";}}
    public record Page(List<View> items,Long nextAfter,boolean automaticComparisonEnabled,boolean notExhaustive){}
    private final ClaimRelationMapper data;private final ClaimMapper claims;private final ClaimStore store;private final ClaimService details;private final ClaimRelationStore relations;private final boolean automatic;
    public ClaimRelationService(ClaimRelationMapper data,ClaimMapper claims,ClaimStore store,ClaimService details,ClaimRelationStore relations,
        @Value("${fragpicker.knowledge.claims.compare-with-enrichment:false}")boolean automatic,@Value("${fragpicker.knowledge.claims.extract-with-enrichment:false}")boolean extraction){
        if(automatic && !extraction)throw new IllegalStateException("Comparison requires claim extraction");
        this.data=data;this.claims=claims;this.store=store;this.details=details;this.relations=relations;this.automatic=automatic;
    }
    private static ApiException error(HttpStatus status,String code){return new ApiException(status,code,"请核对两侧原文、适用条件和观点版本");}
    private static ApiException invalid(){return error(HttpStatus.BAD_REQUEST,"INVALID_CLAIM_COMPARISON");}
    private ClaimRelationMapper.Row row(long owner,long id){var row=id>0?data.get(owner,id):null;if(row==null)throw error(HttpStatus.NOT_FOUND,"CLAIM_COMPARISON_NOT_FOUND");return row;}
    private boolean current(ClaimRelationMapper.Row row){return relations.current(claims.get(row.userId(),row.claimA()),relations.decode(row.basisA())) && relations.current(claims.get(row.userId(),row.claimB()),relations.decode(row.basisB()));}
    private View view(ClaimRelationMapper.Row row){return new View(row.id(),details.get(row.userId(),row.claimA()),details.get(row.userId(),row.claimB()),relations.decode(row.basisA()),relations.decode(row.basisB()),
        row.kind(),row.explanation(),row.originalKind(),row.originalExplanation(),row.model(),row.algorithmVersion(),current(row)?"CURRENT":"STALE",row.userModified(),row.reviewed(),row.hidden(),row.revision(),row.createdAt(),row.updatedAt(),row.userModified()?"USER_CORRECTED":"MODEL_CANDIDATE");}
    public View get(long owner,long id){return view(row(owner,id));}
    public Page page(long owner,Long video,Long other,ClaimComparison.Kind kind,long after,int limit,boolean includeHidden){
        if(owner<1 || after<0 || limit<1 || limit>50 || other!=null && (video==null || other.equals(video)))throw invalid();
        for(var id:new Long[]{video,other})if(id!=null && (id<1 || claims.video(owner,id)==null))throw error(HttpStatus.NOT_FOUND,"CLAIM_SOURCE_NOT_FOUND");
        var rows=data.page(owner,video,other,kind==null?null:kind.name(),after,limit+1,includeHidden);var items=rows.stream().limit(limit).map(this::view).toList();
        return new Page(items,rows.size()>limit?items.getLast().id():null,automatic,true);
    }
    @Transactional(isolation=Isolation.READ_COMMITTED,readOnly=false,timeout=10)
    public View edit(long owner,long id,Edit input){
        if(input==null || input.expectedRevision()==null || input.expectedRevision()<1 || input.kind()==null)throw invalid();
        String explanation;try{explanation=ClaimContent.text(input.explanation(),600,true);}catch(IllegalArgumentException invalid){throw invalid();}
        if(!store.lockOwner(owner))throw error(HttpStatus.UNAUTHORIZED,"SESSION_INVALID");var row=row(owner,id);
        if(input.expectedRevision()!=row.revision())throw error(HttpStatus.CONFLICT,"CLAIM_COMPARISON_CHANGED");
        if(input.reviewedByUser() && !current(row))throw error(HttpStatus.CONFLICT,"CLAIM_COMPARISON_STALE");
        if(data.edit(owner,id,row.revision(),input.kind().name(),explanation,input.reviewedByUser(),input.hidden())!=1)throw new IllegalStateException("Comparison edit lost");return view(row(owner,id));
    }
}
