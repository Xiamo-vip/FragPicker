package com.fragpicker.usage;

import com.fragpicker.integration.chat.ChatModelProperties;
import dev.langchain4j.data.message.*;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.request.*;
import dev.langchain4j.model.chat.response.ChatResponse;
import java.nio.charset.StandardCharsets;
import java.time.*;
import java.util.*;
import java.util.function.Supplier;
import org.slf4j.*;

/** Explicit server-owned leases, not model identity. Enrichment/digest and confirmed non-streaming comparisons. */
public final class UsageGateway {
    private static final Logger log=LoggerFactory.getLogger(UsageGateway.class);
    private final UsageLedgerService ledger;
    private final ChatModelProperties provider;
    private final Supplier<ChatModel> models;
    public UsageGateway(UsageLedgerService ledger,ChatModelProperties provider,Supplier<ChatModel> models){this.ledger=ledger;this.provider=provider;this.models=models;}
    public ChatResponse chat(long owner,long video,ChatRequest request){
        return call(owner,video,request,null,null,null);
    }
    public ChatResponse chat(com.fragpicker.knowledge.EnrichmentLease lease,ChatRequest request){
        return call(lease.userId(),lease.fragmentId(),request,lease,null,null);
    }
    public ChatResponse chat(com.fragpicker.digest.DigestLease lease,String requestHash,ChatRequest request){
        return call(lease.userId(),null,request,null,lease,requestHash);
    }
    public ChatResponse compare(com.fragpicker.knowledge.claim.compare.CompareLease lease,String pricing,ChatRequest request,java.util.function.Consumer<ChatResponse> checkpoint){
        if(lease==null || checkpoint==null || request==null || request.messages()==null || request.messages().size()!=2
            || !(request.messages().get(0) instanceof SystemMessage system) || !(request.messages().get(1) instanceof UserMessage user) || !user.hasSingleText()
            || request.toolSpecifications()!=null && !request.toolSpecifications().isEmpty()
            || request.modelName()!=null && !request.modelName().equals(provider.model()))throw new IllegalArgumentException("Unsupported comparison request");
        var model=models.get();int output=request.maxOutputTokens()==null?provider.maxOutputTokens():Math.min(request.maxOutputTokens(),provider.maxOutputTokens());
        if(output<1)throw new IllegalArgumentException("Invalid comparison output cap");
        var bounded=request.toBuilder().parameters(request.parameters().overrideWith(ChatRequestParameters.builder().maxOutputTokens(output).build())).build();
        long bytes=(long)system.text().getBytes(StandardCharsets.UTF_8).length+user.singleText().getBytes(StandardCharsets.UTF_8).length;
        UsageMapper.Entry ticket;
        try{ticket=ledger.admitComparison(lease,pricing,bytes);}catch(UsageAdmissionFailure denied){throw denied;}catch(RuntimeException failure){throw new UsageAdmissionFailure("AI_USAGE_UNAVAILABLE",LocalDateTime.now(ZoneOffset.UTC).plusSeconds(30));}
        long start=System.nanoTime();ChatResponse response=null;String reason="PROVIDER_ERROR";
        try{response=model.chat(bounded);reason=null;checkpoint.accept(response);return response;}
        finally{
            var usage=response==null?null:response.tokenUsage();Long input=usage==null || usage.inputTokenCount()==null?null:usage.inputTokenCount().longValue();
            Long generated=usage==null || usage.outputTokenCount()==null?null:usage.outputTokenCount().longValue();
            boolean valid=input!=null && generated!=null && input>=0 && generated>=0 && (usage.totalTokenCount()==null || usage.totalTokenCount().longValue()==input+generated);
            try{ledger.finishComparison(ticket.userId(),ticket.id(),valid?input:null,valid?generated:null,Math.max(0,(System.nanoTime()-start)/1000000),valid?null:reason==null?"TOKEN_USAGE_INCOMPLETE":reason);}
            catch(RuntimeException failure){log.warn("Comparison usage checkpoint {} deferred ({})",ticket.id(),failure.getClass().getSimpleName());}
        }
    }
    public void interruptedComparison(long owner,Long usage){
        if(usage==null)return;
        try{var entry=ledger.get(owner,usage);long elapsed=Math.max(0,java.time.Duration.between(entry.createdAt(),LocalDateTime.now(ZoneOffset.UTC)).toMillis());ledger.finishComparison(owner,usage,null,null,elapsed,"CALL_OUTCOME_UNKNOWN");}
        catch(RuntimeException failure){log.warn("Interrupted comparison usage deferred ({})",failure.getClass().getSimpleName());}
    }
    private ChatResponse call(long owner,Long video,ChatRequest request,com.fragpicker.knowledge.EnrichmentLease lease,
            com.fragpicker.digest.DigestLease digest,String hash){
        if(request==null || request.messages()==null || request.messages().size()!=2
            || !(request.messages().get(0) instanceof SystemMessage system) || !(request.messages().get(1) instanceof UserMessage user) || !user.hasSingleText()
            || request.toolSpecifications()!=null && !request.toolSpecifications().isEmpty()
            || request.modelName()!=null && !request.modelName().equals(provider.model()))throw new IllegalArgumentException("Unsupported metered text request");
        ChatModel model=models.get(); // Missing configuration must not reserve/consume an admitted call.
        int output=request.maxOutputTokens()==null?provider.maxOutputTokens():Math.min(request.maxOutputTokens(),provider.maxOutputTokens());
        if(output<1)throw new IllegalArgumentException("Invalid metered output limit");
        var bounded=request.toBuilder().parameters(request.parameters().overrideWith(ChatRequestParameters.builder().maxOutputTokens(output).build())).build();
        long bytes=(long)system.text().getBytes(StandardCharsets.UTF_8).length+user.singleText().getBytes(StandardCharsets.UTF_8).length;
        UsageMapper.Entry ticket;
        try{ticket=digest==null?ledger.admit(owner,video,UUID.randomUUID().toString(),bytes,lease):ledger.admitDigest(digest,hash,UUID.randomUUID().toString(),bytes);}
        catch(UsageAdmissionFailure denied){throw denied;}
        catch(RuntimeException unavailable){throw new UsageAdmissionFailure("AI_USAGE_UNAVAILABLE",LocalDateTime.now(ZoneOffset.UTC).plusSeconds(30));}
        long start=System.nanoTime();ChatResponse response;
        try{response=model.chat(bounded);}
        catch(RuntimeException failure){record(ticket,null,null,start,"PROVIDER_ERROR");throw failure;}
        var usage=response==null?null:response.tokenUsage();
        Long input=usage==null || usage.inputTokenCount()==null?null:usage.inputTokenCount().longValue();
        Long generated=usage==null || usage.outputTokenCount()==null?null:usage.outputTokenCount().longValue();
        boolean valid=input!=null && generated!=null && input>=0 && generated>=0
            && (usage.totalTokenCount()==null || usage.totalTokenCount().longValue()==input+generated);
        record(ticket,valid?input:null,valid?generated:null,start,valid?null:"TOKEN_USAGE_INCOMPLETE");return response;
    }
    private void record(UsageMapper.Entry ticket,Long input,Long output,long start,String reason){
        long elapsed=Math.max(0,(System.nanoTime()-start)/1000000);
        try{ledger.finish(ticket.userId(),ticket.id(),input,output,elapsed,reason);}
        catch(RuntimeException failure){
            // Keep STARTED reservation on disk; never repeat a paid call merely to repair accounting.
            log.warn("Model usage checkpoint {} deferred ({})",ticket.id(),failure.getClass().getSimpleName());
        }
    }
}
