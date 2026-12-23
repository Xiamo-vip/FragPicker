package com.fragpicker.learning.report;

import com.fasterxml.jackson.core.*;
import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
import com.fragpicker.chat.persistence.*;
import com.fragpicker.common.api.ApiException;
import com.fragpicker.usage.UsageLedgerService;
import java.time.*;
import java.util.*;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;

@Service
@Profile("database")
public class ReportChatService {
    @JsonDeserialize(using=InputReader.class)
    public record Input(Long reportId,Long expectedRevision,String inputFingerprint,String pricingFingerprint,Boolean confirmed){
        public Input{if(reportId==null || reportId<1 || expectedRevision==null || expectedRevision<1 || !hash(inputFingerprint) || !hash(pricingFingerprint) || confirmed==null)throw new IllegalArgumentException("Invalid report confirmation");}
        @Override public String toString(){return "ReportChatInput[REDACTED]";}
    }
    public static final class InputReader extends JsonDeserializer<Input>{
        @Override public Input deserialize(JsonParser p,DeserializationContext c)throws java.io.IOException{
            if(p.currentToken()!=JsonToken.START_OBJECT)throw JsonMappingException.from(p,"Invalid report confirmation");
            var values=new HashMap<String,JsonNode>();var allowed=Set.of("reportId","expectedRevision","inputFingerprint","pricingFingerprint","confirmed");
            while(p.nextToken()!=JsonToken.END_OBJECT){if(p.currentToken()!=JsonToken.FIELD_NAME)throw JsonMappingException.from(p,"Invalid report confirmation");String key=p.currentName();if(!allowed.contains(key) || values.containsKey(key))throw JsonMappingException.from(p,"Invalid report confirmation");p.nextToken();values.put(key,p.readValueAsTree());}
            try{if(!values.keySet().equals(allowed))throw new IllegalArgumentException();var id=values.get("reportId");var rev=values.get("expectedRevision");var input=values.get("inputFingerprint");var price=values.get("pricingFingerprint");var confirmed=values.get("confirmed");
                if(!id.isIntegralNumber() || !id.canConvertToLong() || !rev.isIntegralNumber() || !rev.canConvertToLong() || !input.isTextual() || !price.isTextual() || !confirmed.isBoolean())throw new IllegalArgumentException();
                return new Input(id.longValue(),rev.longValue(),input.textValue(),price.textValue(),confirmed.booleanValue());
            }catch(RuntimeException invalid){throw JsonMappingException.from(p,"Invalid report confirmation");}
        }
    }
    public record Preview(String version,PeriodicReportToolReader.View report,String inputFingerprint,boolean confirmationRequired,
        int modelCallsUpperBound,boolean generationAvailable,String unavailableReason,UsageLedgerService.BudgetView budget){
        @Override public String toString(){return "ReportChatPreview[REDACTED]";}
    }
    private final PeriodicReportService reports;private final PeriodicReportToolReader reader;private final ObjectMapper json;
    private final UsageLedgerService usage;private final ChatTurnStore turns;private final ChatTurnMapper turnData;private final ReportChatMapper data;
    public ReportChatService(PeriodicReportService reports,PeriodicReportToolReader reader,ObjectMapper json,UsageLedgerService usage,ChatTurnStore turns,ChatTurnMapper turnData,ReportChatMapper data){this.reports=reports;this.reader=reader;this.json=json;this.usage=usage;this.turns=turns;this.turnData=turnData;this.data=data;}
    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    public Preview preview(long owner,long id){var frame=observation(owner,id);var budget=usage.budget(owner);boolean valid=frame.proof()!=null;
        if(valid)new ReportInterpretation(json).catalog(frame.view());
        boolean available=valid && budget.currentQuote().providerEnabled();return new Preview(ReportInterpretation.VERSION,frame.view(),valid?inputHash(owner,frame):null,true,1,available,!valid?"REPORT_CHAT_EVIDENCE_UNAVAILABLE":available?null:"CHAT_DISABLED",budget);
    }
    private PeriodicReportToolReader.Observation observation(long owner,long id){var detail=reports.get(owner,id);var r=detail.report();var result=reader.read(owner,r.period(),ReportSnapshot.anchor(r.startDate()).toString());if(result.view().reportId()==null || result.view().reportId()!=id)throw error("REPORT_CHAT_CONTEXT_INVALID");return result;}
    @Transactional(isolation=Isolation.REPEATABLE_READ)
    public ChatTurnStore.Start begin(long owner,long session,String key,String message,Input input){
        if(input!=null && !Boolean.TRUE.equals(input.confirmed()))throw error("REPORT_CHAT_CONFIRMATION_REQUIRED");
        var start=turns.begin(owner,session,key,message);var ticket=start.turn();var prior=data.get(owner,ticket.id());
        if(!start.fresh()){
            if(ticket.reportInterpretation()!=(prior!=null) || (input==null)!=(prior==null) || prior!=null && !prior.intentHash().equals(intentHash(ticket.question(),input)))throw error("REPORT_CHAT_REQUEST_REUSED");
            return start;
        }
        if(input==null)return start;
        var p=preview(owner,input.reportId());var current=observation(owner,input.reportId());
        if(!p.generationAvailable())throw error(p.unavailableReason());
        if(current.proof()==null || input.expectedRevision()!=current.proof().revision() || !input.inputFingerprint().equals(inputHash(owner,current)))throw error("REPORT_CHAT_EVIDENCE_CHANGED");
        if(!input.pricingFingerprint().equals(p.budget().currentQuote().fingerprint()))throw error("MODEL_PRICING_CHANGED");
        var row=new ReportChatMapper.Row(ticket.id(),owner,input.reportId(),input.expectedRevision(),current.view().period(),ReportSnapshot.anchor(LocalDate.parse(current.view().startDate())),current.proof().fingerprint(),input.inputFingerprint(),input.pricingFingerprint(),intentHash(ticket.question(),input),ReportInterpretation.VERSION);
        data.insert(row);if(data.mark(owner,ticket.id())!=1)throw error("REPORT_CHAT_CONTEXT_INVALID");
        return new ChatTurnStore.Start(turnData.byKey(owner,session,ticket.idempotencyKey()),true);
    }
    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    public PeriodicReportToolReader.Observation bound(long owner,StoredChatTurn ticket){
        if(ticket==null || ticket.userId()!=owner)throw error("REPORT_CHAT_CONTEXT_INVALID");
        var required=data.required(owner,ticket.id());var row=data.get(owner,ticket.id());
        if(required==null || required!=ticket.reportInterpretation() || required!=(row!=null))throw error("REPORT_CHAT_CONTEXT_INVALID");
        if(row==null)return null;
        var current=reader.read(owner,row.periodKind(),row.anchorDate().toString());
        if(!matches(row,current) || !row.intentHash().equals(intentHash(ticket.question(),new Input(row.reportId(),row.reportRevision(),row.inputFingerprint(),row.pricingFingerprint(),true))))throw error("REPORT_CHAT_EVIDENCE_CHANGED");
        return current;
    }
    public static boolean matches(ReportChatMapper.Row row,PeriodicReportToolReader.Observation observed){return row!=null && ReportInterpretation.VERSION.equals(row.algorithmVersion()) && observed!=null && observed.proof()!=null
        && row.reportId()==observed.proof().reportId() && row.reportRevision()==observed.proof().revision() && row.factsFingerprint().equals(observed.proof().fingerprint()) && row.inputFingerprint().equals(inputHash(row.userId(),observed));}
    public static String inputHash(long owner,PeriodicReportToolReader.Observation observed){var p=observed.proof();return ReportSnapshot.hash(String.join("\n",ReportInterpretation.VERSION,""+owner,""+p.reportId(),""+p.revision(),p.fingerprint()));}
    public static String intentHash(String message,Input i){return ReportSnapshot.hash(message+"\n"+i.reportId()+"\n"+i.expectedRevision()+"\n"+i.inputFingerprint()+"\n"+i.pricingFingerprint()+"\n"+ReportInterpretation.VERSION);}
    private static boolean hash(String s){return s!=null && s.matches("[a-f0-9]{64}");}
    static ApiException error(String code){return new ApiException(HttpStatus.CONFLICT,code,"请核对当前报告、版本和费用后再确认；原请求不会自动改写");}
}
