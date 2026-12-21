package com.fragpicker.usage;

import com.fragpicker.chat.persistence.StoredChatTurn;
import com.fragpicker.integration.chat.ChatModelProperties;
import dev.langchain4j.data.message.*;
import dev.langchain4j.model.chat.StreamingChatModel;
import dev.langchain4j.model.chat.request.*;
import dev.langchain4j.model.chat.response.*;
import java.nio.charset.StandardCharsets;
import java.time.*;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import org.slf4j.*;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;

/** Durable round admission before I/O; late usage is accounted even when UI delivery has stopped. */
@Service
@Profile("database")
public class StreamingUsageGateway {
    private static final Logger log=LoggerFactory.getLogger(StreamingUsageGateway.class);
    private final UsageLedgerService ledger;
    private final ChatModelProperties provider;
    public StreamingUsageGateway(UsageLedgerService ledger,ChatModelProperties provider){this.ledger=ledger;this.provider=provider;}
    public Call prepare(StoredChatTurn turn,int round,ChatRequest request){
        if(turn==null || request==null || request.messages()==null || request.messages().isEmpty()
            || request.modelName()!=null && !request.modelName().equals(provider.model()))throw new IllegalArgumentException("Invalid managed streaming request");
        long bytes=0;
        for(var message:request.messages()){
            if(message instanceof SystemMessage m)bytes+=bytes(m.text());
            else if(message instanceof UserMessage m && m.hasSingleText())bytes+=bytes(m.singleText());
            else if(message instanceof AiMessage m){
                bytes+=bytes(m.text())+bytes(m.thinking());
                if(m.toolExecutionRequests()!=null)for(var tool:m.toolExecutionRequests())bytes+=bytes(tool.id())+bytes(tool.name())+bytes(tool.arguments());
            }else if(message instanceof ToolExecutionResultMessage m && m.hasSingleText())bytes+=bytes(m.text())+bytes(m.id())+bytes(m.toolName());
            else throw new IllegalArgumentException("Only managed text conversation messages are supported");
        }
        if(request.toolSpecifications()!=null)for(var tool:request.toolSpecifications())bytes+=bytes(tool.toJson());
        int output=request.maxOutputTokens()==null?provider.maxOutputTokens():Math.min(request.maxOutputTokens(),provider.maxOutputTokens());
        if(output<1)throw new IllegalArgumentException("Invalid streaming output ceiling");
        var bounded=request.toBuilder().parameters(request.parameters().overrideWith(ChatRequestParameters.builder().maxOutputTokens(output).build())).build();
        UsageMapper.Entry entry;
        try{entry=ledger.admitChat(turn,round,UUID.randomUUID().toString(),bytes);}
        catch(UsageAdmissionFailure denied){throw denied;}
        catch(RuntimeException unavailable){throw new UsageAdmissionFailure("AI_USAGE_UNAVAILABLE",LocalDateTime.now(ZoneOffset.UTC).plusSeconds(30));}
        return new Call(entry,bounded);
    }
    private static long bytes(String value){return value==null?0:value.getBytes(StandardCharsets.UTF_8).length;}
    public final class Call implements AutoCloseable {
        private final UsageMapper.Entry entry;
        private final ChatRequest request;
        private final AtomicBoolean started=new AtomicBoolean();
        private volatile long start=System.nanoTime();
        private Call(UsageMapper.Entry entry,ChatRequest request){this.entry=entry;this.request=request;}
        public void start(StreamingChatModel model,StreamingChatResponseHandler downstream){
            if(!started.compareAndSet(false,true))throw new IllegalStateException("Streaming call already started");
            start=System.nanoTime();
            var handler=new StreamingChatResponseHandler(){
                @Override public void onPartialResponse(PartialResponse part,PartialResponseContext context){downstream.onPartialResponse(part,context);}
                @Override public void onPartialThinking(PartialThinking part,PartialThinkingContext context){downstream.onPartialThinking(part,context);}
                @Override public void onPartialToolCall(PartialToolCall part,PartialToolCallContext context){downstream.onPartialToolCall(part,context);}
                @Override public void onCompleteToolCall(CompleteToolCall call){downstream.onCompleteToolCall(call);}
                @Override public void onUnmappedRawEvent(Object event){downstream.onUnmappedRawEvent(event);}
                @Override public void onCompleteResponse(ChatResponse response){
                    var tokens=response==null?null:response.tokenUsage();
                    Long input=tokens==null || tokens.inputTokenCount()==null?null:tokens.inputTokenCount().longValue();
                    Long output=tokens==null || tokens.outputTokenCount()==null?null:tokens.outputTokenCount().longValue();
                    boolean valid=input!=null && output!=null && input>=0 && output>=0
                        && (tokens.totalTokenCount()==null || tokens.totalTokenCount().longValue()==input+output);
                    record(valid?input:null,valid?output:null,valid?null:"TOKEN_USAGE_INCOMPLETE");
                    downstream.onCompleteResponse(response);
                }
                @Override public void onError(Throwable error){record(null,null,"PROVIDER_ERROR");downstream.onError(error);}
            };
            try{model.chat(request,handler);}catch(RuntimeException error){handler.onError(error);}
        }
        private void record(Long input,Long output,String reason){
            long elapsed=Math.max(0,(System.nanoTime()-start)/1000000);
            boolean interrupted=Thread.interrupted();
            try{ledger.finishStream(entry.userId(),entry.id(),input,output,elapsed,reason);}
            catch(RuntimeException unavailable){log.warn("Streaming usage checkpoint {} deferred ({})",entry.id(),unavailable.getClass().getSimpleName());}
            finally{if(interrupted)Thread.currentThread().interrupt();}
        }
        /** No refund on cancellation/timeout. A trusted late complete callback may reconcile UNKNOWN once. */
        @Override public void close(){record(null,null,"STREAM_CLOSED");}
    }
}
