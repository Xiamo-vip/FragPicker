package com.fragpicker.learning.action;

import com.fragpicker.review.ReviewDraftSourceMapper;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fragpicker.integration.chat.ChatModelProperties;
import com.fragpicker.usage.*;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.request.ChatRequestParameters;
import dev.langchain4j.model.chat.response.ChatResponse;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.function.Supplier;

/** Internal bounded SDK invocation, not a poller or public task API. Paid I/O follows committed admission. */
public final class ActionAiUsageGateway {
    private final UsageLedgerService usage;private final ActionAiMapper jobs;private final ActionAiQueue inputs;
    private final ActionAiResponseStore responses;private final ObjectMapper json;private final ChatModelProperties properties;private final Supplier<ChatModel> models;
    public ActionAiUsageGateway(UsageLedgerService usage,ActionAiMapper jobs,ActionAiQueue inputs,ActionAiResponseStore responses,ObjectMapper json,ChatModelProperties properties,Supplier<ChatModel> models){
        this.usage=usage;this.jobs=jobs;this.inputs=inputs;this.responses=responses;this.json=json;this.properties=properties;this.models=models;
    }
    public ActionModelDrafts.Result generate(ActionAiQueue.Lease lease,String pricing){
        var row=jobs.get(lease.owner(),lease.id());
        if(row==null || !row.state().equals("RUNNING") || !Objects.equals(row.leaseToken(),lease.token()))throw new IllegalStateException("Action AI generation lease unavailable");
        if(row.leaseExpiresAt()==null || !row.leaseExpiresAt().isAfter(jobs.now()) || row.callState().equals("STARTED"))throw new UsageAdmissionFailure("AI_BUDGET_LEASE_CHANGED",jobs.now().plusHours(1));
        var snapshot=inputs.confirmedInput(row);var parser=new ActionModelDrafts(json);
        var samples=snapshot.sources().stream().map(ReviewDraftSourceMapper.Source::sample).toList();
        if(row.callState().equals("RESPONSE_SAVED")){
            if(row.usageId()==null || !usage.get(lease.owner(),row.usageId()).purpose().equals("ACTION_GENERATE"))throw new IllegalStateException("Action AI response usage unavailable");
            return parser.parse(row.responseText(),snapshot.goal(),samples);
        }
        var request=parser.request(snapshot.goal(),samples);var model=models.get();
        request=request.toBuilder().parameters(request.parameters().overrideWith(ChatRequestParameters.builder().maxOutputTokens(Math.min(4096,properties.maxOutputTokens())).build())).build();
        long bytes=request.messages().stream().mapToLong(m->m instanceof dev.langchain4j.data.message.SystemMessage s?s.text().getBytes(StandardCharsets.UTF_8).length:((dev.langchain4j.data.message.UserMessage)m).singleText().getBytes(StandardCharsets.UTF_8).length).sum();
        var receipt=usage.admitActionAi(lease,pricing,bytes);long started=System.nanoTime();ChatResponse response=null;
        try{
            response=model.chat(request);String text=response==null || response.aiMessage()==null?null:response.aiMessage().text();
            responses.save(lease,text);return parser.parse(text,snapshot.goal(),samples);
        }finally{
            var tokens=response==null?null:response.tokenUsage();Long input=tokens==null || tokens.inputTokenCount()==null?null:tokens.inputTokenCount().longValue();
            Long output=tokens==null || tokens.outputTokenCount()==null?null:tokens.outputTokenCount().longValue();
            boolean valid=input!=null && output!=null && input>=0 && output>=0 && (tokens.totalTokenCount()==null || tokens.totalTokenCount().longValue()==input+output);
            // A local persistence/settlement error must never be repaired by retrying the network call.
            usage.finishActionAi(lease.owner(),receipt.id(),valid?input:null,valid?output:null,Math.max(0,(System.nanoTime()-started)/1000000),valid?null:"ACTION_AI_USAGE_UNKNOWN");
        }
    }
}
