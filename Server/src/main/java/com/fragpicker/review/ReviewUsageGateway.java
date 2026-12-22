package com.fragpicker.review;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fragpicker.integration.chat.ChatModelProperties;
import com.fragpicker.usage.UsageLedgerService;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.request.ChatRequestParameters;
import dev.langchain4j.model.chat.response.ChatResponse;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.function.Supplier;

/** No poller: caller must hold a durable lease. All paid I/O follows committed admission. */
public final class ReviewUsageGateway {
    private final UsageLedgerService ledger;private final ReviewGenerationMapper jobs;private final ReviewGenerationResponseStore responses;
    private final ObjectMapper json;private final ChatModelProperties properties;private final Supplier<ChatModel> models;
    public ReviewUsageGateway(UsageLedgerService ledger,ReviewGenerationMapper jobs,ReviewGenerationResponseStore responses,ObjectMapper json,ChatModelProperties properties,Supplier<ChatModel> models){this.ledger=ledger;this.jobs=jobs;this.responses=responses;this.json=json;this.properties=properties;this.models=models;}
    public ReviewDrafts.Batch generate(ReviewGenerationQueue.Lease lease,String pricing){
        var row=jobs.get(lease.owner(),lease.id());
        if(row==null || !row.state().equals("RUNNING") || !Objects.equals(row.leaseToken(),lease.token()))throw new IllegalStateException("Review generation lease unavailable");
        ReviewDraftPreviewService.Snapshot snapshot;
        try{snapshot=json.readValue(row.inputJson(),ReviewDraftPreviewService.Snapshot.class);}catch(com.fasterxml.jackson.core.JsonProcessingException e){throw new IllegalStateException("Invalid review snapshot");}
        if(snapshot.owner()!=lease.owner() || snapshot.segmentId()!=row.segmentId() || snapshot.fragmentId()!=row.fragmentId()
            || !row.algorithmVersion().equals(ReviewDrafts.VERSION) || !snapshot.draftVersion().equals(row.algorithmVersion()))throw new IllegalStateException("Review snapshot scope changed");
        try{
            String digest=HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(json.writeValueAsString(snapshot).getBytes(StandardCharsets.UTF_8)));
            if(!digest.equals(row.inputHash()))throw new IllegalStateException("Review snapshot version mismatch");
        }catch(java.security.NoSuchAlgorithmException | com.fasterxml.jackson.core.JsonProcessingException e){throw new IllegalStateException("Invalid review snapshot version");}
        var parser=new ReviewDrafts(json);var samples=snapshot.sources().stream().map(ReviewDraftSourceMapper.Source::sample).toList();
        if(row.callState().equals("RESPONSE_SAVED"))return parser.parse(row.responseText(),samples);
        var model=models.get();var request=parser.request(samples);
        request=request.toBuilder().parameters(request.parameters().overrideWith(ChatRequestParameters.builder().maxOutputTokens(Math.min(4096,properties.maxOutputTokens())).build())).build();
        long bytes=request.messages().stream().mapToLong(m->m instanceof dev.langchain4j.data.message.SystemMessage s?s.text().getBytes(StandardCharsets.UTF_8).length:((dev.langchain4j.data.message.UserMessage)m).singleText().getBytes(StandardCharsets.UTF_8).length).sum();
        var ticket=ledger.admitReview(lease,pricing,bytes);long start=System.nanoTime();ChatResponse response=null;
        try{
            response=model.chat(request);String text=response==null || response.aiMessage()==null?null:response.aiMessage().text();
            responses.save(lease,text);return parser.parse(text,samples);
        }finally{
            var usage=response==null?null:response.tokenUsage();Long input=usage==null || usage.inputTokenCount()==null?null:usage.inputTokenCount().longValue();
            Long output=usage==null || usage.outputTokenCount()==null?null:usage.outputTokenCount().longValue();
            boolean valid=input!=null && output!=null && input>=0 && output>=0 && (usage.totalTokenCount()==null || usage.totalTokenCount().longValue()==input+output);
            // Settlement failure surfaces to caller; never retry the model to repair local persistence.
            ledger.finishReview(lease.owner(),ticket.id(),valid?input:null,valid?output:null,Math.max(0,(System.nanoTime()-start)/1000000),valid?null:"REVIEW_USAGE_UNKNOWN");
        }
    }
}
