package com.fragpicker.knowledge;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fragpicker.ingestion.*;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;
import java.util.*;

@Service
@Profile("database")
public class EnrichmentStore {
    private final com.fragpicker.knowledge.claim.ClaimStore claims;
    private final com.fragpicker.knowledge.claim.ClaimRelationStore relations;
    private final EnrichmentMapper jobs;
    private final FragmentRecordMapper fragments;
    private final EnrichmentProperties properties;
    private final ObjectMapper json;
    public EnrichmentStore(EnrichmentMapper jobs, FragmentRecordMapper fragments, EnrichmentProperties properties, ObjectMapper json) {
        this(jobs,fragments,properties,json,null);
    }
    public EnrichmentStore(EnrichmentMapper jobs,FragmentRecordMapper fragments,EnrichmentProperties properties,ObjectMapper json,com.fragpicker.knowledge.claim.ClaimStore claims){
        this(jobs,fragments,properties,json,claims,null);
    }
    @org.springframework.beans.factory.annotation.Autowired
    public EnrichmentStore(EnrichmentMapper jobs,FragmentRecordMapper fragments,EnrichmentProperties properties,ObjectMapper json,com.fragpicker.knowledge.claim.ClaimStore claims,com.fragpicker.knowledge.claim.ClaimRelationStore relations){
        this.relations=relations;
        this.claims=claims;
        properties.validate(); this.jobs = jobs; this.fragments = fragments; this.properties = properties; this.json = json;
    }
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Optional<EnrichmentLease> claim() {
        var job = jobs.lockNext(); if (job == null) return Optional.empty();
        if (job.getKnowledgeAttemptCount() >= properties.maxAttempts()) {
            finish(job.getId(), job.getFragmentId(), job.getUserId(), "FAILED", "KNOWLEDGE_LEASE_EXPIRED", 0); return Optional.empty();
        }
        String owner = UUID.randomUUID().toString();
        if (jobs.claim(job.getId(), owner, properties.leaseDuration().toSeconds()) != 1) throw new IllegalStateException("Missing enrichment job");
        updateFragment(job.getFragmentId(), job.getUserId(), "KNOWLEDGE_ENRICHING");
        return Optional.of(new EnrichmentLease(job.getId(), job.getFragmentId(), job.getUserId(), job.getVersion() + 1, owner, job.getKnowledgeAttemptCount() + 1));
    }
    public KnowledgeSource source(EnrichmentLease lease) {
        var source = jobs.source(lease); if (source == null) throw new IllegalStateException("Missing normalized knowledge"); return source;
    }
    public List<KnowledgeSample> evidence(EnrichmentLease lease) { return jobs.evidence(lease); }
    public List<String> samples(EnrichmentLease lease) { return evidence(lease).stream().map(KnowledgeSample::text).toList(); }
    public com.fragpicker.knowledge.claim.ClaimComparison.Context priorClaims(EnrichmentLease lease,KnowledgeSource source){
        if(relations==null)throw new IllegalStateException("Comparison lookup required");
        return relations.context(lease.userId(),lease.fragmentId(),source);
    }
    @Transactional
    public boolean complete(EnrichmentLease lease, EnrichmentResult result, String model) {
        return complete(lease,result,model,result.concepts().isEmpty() && result.claimExtraction()==null ? List.of() : evidence(lease));
    }
    @Transactional
    public boolean complete(EnrichmentLease lease, EnrichmentResult result, String model, List<KnowledgeSample> supplied) {
        return complete(lease,result,model,supplied,com.fragpicker.knowledge.claim.ClaimComparison.Context.none());
    }
    @Transactional
    public boolean complete(EnrichmentLease lease,EnrichmentResult result,String model,List<KnowledgeSample> supplied,com.fragpicker.knowledge.claim.ClaimComparison.Context prior){
        if(claims!=null && !claims.lockOwner(lease.userId()))return false;
        if (jobs.lockValid(lease) == null) return false;
        if (model == null || model.isBlank() || model.length() > 128) throw new IllegalArgumentException("Invalid enrichment model ID");
        if (supplied == null || supplied.size() > 8 || supplied.stream().anyMatch(Objects::isNull))
            throw new IllegalArgumentException("Invalid evidence snapshot");
        if (!result.concepts().isEmpty() || result.claimExtraction()!=null) for (var sample : supplied) {
            // Validate the exact snapshot, not a new sampling plan: late OCR may change the slot budget.
            if (!sample.equals(jobs.original(lease,sample.sourceKind(),sample.sourceOrdinal())))
                throw new IllegalArgumentException("Concept evidence changed or is not owned");
        }
        var evidence = supplied.stream().map(s -> EnrichmentResult.Concept.canonical(s.text())).toList();
        if (result.concepts().stream().anyMatch(c -> evidence.stream().noneMatch(s -> s.contains(EnrichmentResult.Concept.canonical(c.quote())))))
            throw new IllegalArgumentException("Concept evidence is not owned source text");
        try {
            if (jobs.save(lease, result, json.writeValueAsString(result.points()), json.writeValueAsString(result.categories()), model, json.writeValueAsString(result.concepts())) != 1) throw new IllegalStateException("Missing knowledge to enrich");
        } catch (com.fasterxml.jackson.core.JsonProcessingException invalid) { throw new IllegalStateException("Cannot encode enrichment"); }
        if(result.claimExtraction()!=null){
            if(claims==null)throw new IllegalStateException("Claim projection required");
            claims.project(lease.userId(),lease.fragmentId(),result.claimExtraction(),supplied,model);
            if(result.claimExtraction().relations()!=null){
                if(relations==null || prior==null)throw new IllegalStateException("Comparison projection required");
                relations.project(lease.userId(),lease.fragmentId(),result.claimExtraction(),prior,model);
            }
        }
        finish(lease.jobId(), lease.fragmentId(), lease.userId(), "INDEX_PENDING", null, 0); return true;
    }
    @Transactional
    public boolean fail(EnrichmentLease lease, String error, boolean retryable) {
        if (jobs.lockValid(lease) == null) return false;
        if (error == null || !error.matches("[A-Z_]{1,64}")) throw new IllegalArgumentException("Invalid enrichment error code");
        finish(lease.jobId(), lease.fragmentId(), lease.userId(), retryable && lease.attempt() < properties.maxAttempts() ? "KNOWLEDGE_PENDING" : "FAILED", error, properties.retryDelay(lease.attempt())); return true;
    }
    @Transactional
    public boolean defer(EnrichmentLease lease,String error,java.time.LocalDateTime due) {
        if(jobs.lockValid(lease)==null)return false;
        if(error==null || !error.matches("AI_(BUDGET_[A-Z_]+|USAGE_UNAVAILABLE)") || due==null)throw new IllegalArgumentException("Invalid budget wait");
        if(jobs.defer(lease.jobId(),error,due)!=1)throw new IllegalStateException("Budget wait lost");
        updateFragment(lease.fragmentId(),lease.userId(),"KNOWLEDGE_PENDING");return true;
    }
    private void finish(long id, long fragment, long user, String stage, String error, long delay) {
        if (jobs.finish(id, stage, error, delay) != 1) throw new IllegalStateException("Missing enrichment state"); updateFragment(fragment, user, stage);
    }
    private void updateFragment(long id, long user, String stage) {
        if (fragments.update(null, Wrappers.<FragmentRecord>lambdaUpdate().eq(FragmentRecord::getId, id).eq(FragmentRecord::getUserId, user).set(FragmentRecord::getStatus, stage)) != 1) throw new IllegalStateException("Missing enrichment fragment");
    }
}
