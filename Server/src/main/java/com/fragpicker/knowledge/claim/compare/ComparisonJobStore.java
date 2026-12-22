package com.fragpicker.knowledge.claim.compare;

import com.fasterxml.jackson.databind.*;
import com.fragpicker.knowledge.claim.*;
import java.nio.charset.StandardCharsets;
import java.time.*;
import java.util.*;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;

@Service
@Profile("database")
@Transactional(isolation=Isolation.READ_COMMITTED,timeout=10)
public class ComparisonJobStore {
    public record Claimed(CompareLease lease,boolean interrupted){}
    public record Report(List<ClaimPairComparer.Assessment> assessments,List<ClaimRelationStore.Applied> relations,boolean notExhaustive){}
    private final ComparisonJobMapper jobs;private final ClaimMapper claims;private final ClaimStore claimStore;private final ClaimRelationStore relations;private final ComparisonProperties properties;private final ObjectMapper json;
    public ComparisonJobStore(ComparisonJobMapper jobs,ClaimMapper claims,ClaimStore claimStore,ClaimRelationStore relations,ComparisonProperties properties,ObjectMapper json){
        this.jobs=jobs;this.claims=claims;this.claimStore=claimStore;this.relations=relations;this.properties=properties;properties.validate();
        this.json=json.copy().enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES).enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).enable(com.fasterxml.jackson.core.JsonParser.Feature.STRICT_DUPLICATE_DETECTION);
    }
    public String encode(Object value){try{return json.writeValueAsString(value);}catch(com.fasterxml.jackson.core.JsonProcessingException e){throw new IllegalArgumentException("Invalid comparison JSON");}}
    public CompareInput input(String value){try{if(value==null || value.length()>150000)throw new IllegalArgumentException();return json.readValue(value,CompareInput.class);}catch(Exception invalid){throw new IllegalStateException("Invalid stored comparison input");}}
    public Report report(String value){try{return value==null?null:json.readValue(value,Report.class);}catch(com.fasterxml.jackson.core.JsonProcessingException invalid){throw new IllegalStateException("Invalid stored comparison report");}}
    public String hash(Object value){try{return HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(encode(value).getBytes(StandardCharsets.UTF_8)));}catch(java.security.NoSuchAlgorithmException impossible){throw new IllegalStateException(impossible);}}
    public String hashInput(CompareInput input){return hash(List.of(ClaimPairComparer.VERSION,input));}
    public CompareInput snapshot(long owner,List<Long> videos){
        var selected=new ArrayList<CompareInput.Snapshot>();
        for(long video:videos){var v=claims.video(owner,video);if(v==null)throw new com.fragpicker.common.api.ApiException(org.springframework.http.HttpStatus.NOT_FOUND,"CLAIM_SOURCE_NOT_FOUND","请核对本人视频");
            int count=0;for(var row:jobs.candidates(owner,video)){
                if(!claimStore.current(row,claims.sourceWindow(owner,video,row.sourceKind(),row.sourceOrdinal(),row.evidenceQuote())))continue;
                selected.add(new CompareInput.Snapshot(row.id(),video,row.revision(),claimStore.decode(row.fieldsJson()),row.startMs(),row.endMs(),row.sourceHash(),v.title(),v.author()));if(++count==3)break;
            }
        }selected.sort(Comparator.comparingLong(CompareInput.Snapshot::claimId));return new CompareInput(videos,selected);
    }
    public Map<Long,ClaimMapper.Row> current(long owner,CompareInput input){
        var result=new LinkedHashMap<Long,ClaimMapper.Row>();
        for(var c:input.claims()){
            var row=claims.get(owner,c.claimId());
            var video=claims.video(owner,c.videoId());
            if(row==null || row.fragmentId()!=c.videoId() || row.revision()!=c.revision() || row.hidden() || !row.sourceHash().equals(c.sourceHash())
                || video==null || !Objects.equals(video.title(),c.title()) || !Objects.equals(video.author(),c.author())
                || row.startMs()!=c.startMs() || row.endMs()!=c.endMs() || !claimStore.decode(row.fieldsJson()).equals(c.content())
                || !claimStore.current(row,claims.sourceWindow(owner,row.fragmentId(),row.sourceKind(),row.sourceOrdinal(),row.evidenceQuote())))return Map.of();
            result.put(row.id(),row);
        }return result;
    }
    private ComparisonJobMapper.Row owned(CompareLease lease){
        if(!claimStore.lockOwner(lease.userId()))return null;var row=jobs.lock(lease.userId(),lease.id());
        return row!=null && Objects.equals(row.leaseToken(),lease.token())?row:null;
    }
    public Optional<Claimed> claim(){
        var next=jobs.next();if(next==null || !claimStore.lockOwner(next.userId()))return Optional.empty();var row=jobs.lock(next.userId(),next.id());if(row==null)return Optional.empty();
        var now=LocalDateTime.now(ZoneOffset.UTC);
        boolean expired=row.state().equals("RUNNING") && row.leaseExpiresAt()!=null && !row.leaseExpiresAt().isAfter(now);
        boolean due=Set.of("PENDING","BUDGET_WAIT").contains(row.state()) && row.leaseToken()==null && !row.dueAt().isAfter(now);
        if(!expired && !due)return Optional.empty();
        if(row.callState().equals("STARTED")){jobs.unknown(row.userId(),row.id());return Optional.of(new Claimed(new CompareLease(row.id(),row.userId(),row.leaseToken()),true));}
        String token=UUID.randomUUID().toString();jobs.claim(row.userId(),row.id(),token,properties.leaseDuration().toSeconds());return Optional.of(new Claimed(new CompareLease(row.id(),row.userId(),token),false));
    }
    public ComparisonJobMapper.Row prepare(CompareLease lease){
        var row=owned(lease);if(row==null || !row.state().equals("RUNNING") || !row.leaseExpiresAt().isAfter(LocalDateTime.now(ZoneOffset.UTC)))return null;
        if(!row.algorithmVersion().equals(ClaimPairComparer.VERSION)){jobs.stop(row.userId(),row.id(),"FAILED","COMPARISON_VERSION_UNSUPPORTED",LocalDateTime.now(ZoneOffset.UTC));return null;}
        var input=input(row.inputJson());if(!input.ready() || current(row.userId(),input).size()!=input.claims().size()){jobs.stop(row.userId(),row.id(),"FAILED","COMPARISON_INPUT_CHANGED",LocalDateTime.now(ZoneOffset.UTC));return null;}return row;
    }
    public boolean response(CompareLease lease,String text){
        var row=owned(lease);if(row==null || !Set.of("RUNNING","UNKNOWN").contains(row.state()) || !row.callState().equals("STARTED"))return false;
        if(text==null || text.isBlank() || text.length()>32768){jobs.stop(row.userId(),row.id(),"FAILED","COMPARISON_RESPONSE_INVALID",LocalDateTime.now(ZoneOffset.UTC));return false;}
        return jobs.response(lease,text,properties.leaseDuration().toSeconds())==1;
    }
    public boolean publish(CompareLease lease,ClaimPairComparer comparer){
        var row=owned(lease);if(row==null || !row.state().equals("RUNNING") || !row.callState().equals("RESPONSE_SAVED"))return false;
        var input=input(row.inputJson());var current=current(row.userId(),input);
        if(current.size()!=input.claims().size()){jobs.stop(row.userId(),row.id(),"FAILED","COMPARISON_INPUT_CHANGED",LocalDateTime.now(ZoneOffset.UTC));return false;}
        var assessments=comparer.parse(row.responseText(),input);var applied=relations.projectSelected(row.userId(),assessments,current,row.model());
        if(jobs.complete(lease,encode(new Report(assessments,applied,true)))!=1)throw new IllegalStateException("Comparison publication lost");return true;
    }
    public void budgetWait(CompareLease lease,com.fragpicker.usage.UsageAdmissionFailure denied){
        var row=owned(lease);if(row==null || !row.state().equals("RUNNING"))return;
        if(row.callState().equals("NOT_STARTED"))jobs.stop(row.userId(),row.id(),"BUDGET_WAIT",denied.code(),denied.retryAt());
        else if(row.callState().equals("STARTED"))jobs.unknown(row.userId(),row.id());
    }
    public void failedCall(CompareLease lease){
        var row=owned(lease);if(row==null || !row.state().equals("RUNNING"))return;
        if(row.callState().equals("STARTED"))jobs.unknown(row.userId(),row.id());
        else if(row.callState().equals("RESPONSE_SAVED"))localFailure(lease);
        else jobs.stop(row.userId(),row.id(),"FAILED","COMPARISON_MODEL_UNAVAILABLE",LocalDateTime.now(ZoneOffset.UTC));
    }
    public void invalidResponse(CompareLease lease){var row=owned(lease);if(row!=null && row.state().equals("RUNNING"))jobs.stop(row.userId(),row.id(),"FAILED","COMPARISON_RESPONSE_INVALID",LocalDateTime.now(ZoneOffset.UTC));}
    public void localFailure(CompareLease lease){var row=owned(lease);if(row!=null && row.state().equals("RUNNING") && row.callState().equals("RESPONSE_SAVED"))
        jobs.localFailure(lease,row.localAttempts()+1>=properties.localRetries()?"FAILED":"PENDING","COMPARISON_PERSISTENCE_FAILED");}
}
