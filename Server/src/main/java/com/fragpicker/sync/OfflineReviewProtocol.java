package com.fragpicker.sync;

import com.fasterxml.jackson.core.*;
import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
import com.fragpicker.common.api.ApiException;
import java.io.IOException;
import java.time.*;
import java.time.temporal.ChronoUnit;
import java.util.*;
import org.springframework.http.HttpStatus;

/** Bounded streaming readers: an oversized array is rejected before its remaining elements are materialized. */
public final class OfflineReviewProtocol {
    public static final String VERSION="OFFLINE_REVIEW_SYNC_V1";
    public static final int MAX_EVENTS=32,MAX_LOOKUP=64;
    public record Entry(String eventId,long cardId,long cardRevision,String rating,Instant reviewedAt,String algorithmVersion){
        public Entry {
            uuid(eventId);
            if(cardId<1 || cardRevision<1 || cardRevision==Long.MAX_VALUE || !Set.of("AGAIN","HARD","GOOD","EASY").contains(rating==null?"":rating)
                || reviewedAt==null || !reviewedAt.equals(reviewedAt.truncatedTo(ChronoUnit.MILLIS))
                || algorithmVersion==null || !algorithmVersion.matches("[A-Z0-9_.-]{1,96}"))throw invalid();
        }
        @Override public String toString(){return "OfflineReviewEntry[REDACTED]";}
    }
    @JsonDeserialize(using=BatchReader.class)
    public record Batch(String version,List<Entry> events){
        public Batch {OfflineReviewProtocol.version(version);if(events==null || events.isEmpty() || events.size()>MAX_EVENTS || events.stream().anyMatch(Objects::isNull)
            || events.stream().map(Entry::eventId).distinct().count()!=events.size())throw invalid();events=List.copyOf(events);}
        @Override public String toString(){return "OfflineReviewBatch[REDACTED]";}
    }
    @JsonDeserialize(using=CardsReader.class)
    public record Cards(String version,List<Long> cardIds){
        public Cards {OfflineReviewProtocol.version(version);if(cardIds==null || cardIds.isEmpty() || cardIds.size()>MAX_LOOKUP || cardIds.stream().anyMatch(x->x==null || x<1) || new HashSet<>(cardIds).size()!=cardIds.size())throw invalid();cardIds=List.copyOf(cardIds);}
        @Override public String toString(){return "OfflineCardLookup[REDACTED]";}
    }
    @JsonDeserialize(using=ReceiptsReader.class)
    public record Receipts(String version,List<String> eventIds){
        public Receipts {OfflineReviewProtocol.version(version);if(eventIds==null || eventIds.isEmpty() || eventIds.size()>MAX_LOOKUP)throw invalid();eventIds.forEach(OfflineReviewProtocol::uuid);if(new HashSet<>(eventIds).size()!=eventIds.size())throw invalid();eventIds=List.copyOf(eventIds);}
        @Override public String toString(){return "OfflineReceiptLookup[REDACTED]";}
    }
    public static ApiException invalid(){return new ApiException(HttpStatus.BAD_REQUEST,"SYNC_INVALID_REQUEST","请检查同步版本、事件标识、评分和实际复习时间");}
    private static void version(String v){if(!VERSION.equals(v))throw invalid();}
    private static void uuid(String s){try{if(s==null || s.length()!=36 || !UUID.fromString(s).toString().equals(s))throw invalid();}catch(RuntimeException e){throw invalid();}}
    private static void start(JsonParser p)throws IOException{p.enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION);if(p.currentToken()!=JsonToken.START_OBJECT)throw invalid();}
    private static String field(JsonParser p,Set<String> allowed,Set<String> seen)throws IOException{
        var t=p.nextToken();if(t==JsonToken.END_OBJECT){if(!seen.equals(allowed))throw invalid();return null;}
        if(t!=JsonToken.FIELD_NAME || !allowed.contains(p.currentName()) || !seen.add(p.currentName()))throw invalid();String k=p.currentName();if(p.nextToken()==null)throw invalid();return k;
    }
    private static String text(JsonParser p,int max)throws IOException{if(p.currentToken()!=JsonToken.VALUE_STRING || p.getTextLength()>max)throw invalid();return p.getText();}
    private static long number(JsonParser p)throws IOException{if(p.currentToken()!=JsonToken.VALUE_NUMBER_INT)throw invalid();return p.getLongValue();}
    private static void array(JsonParser p){if(p.currentToken()!=JsonToken.START_ARRAY)throw invalid();}
    private static void finish(JsonParser p)throws IOException{if(p.getParsingContext().inRoot() && p.nextToken()!=null)throw invalid();}
    private static Entry entry(JsonParser p)throws IOException{
        start(p);String id=null,rating=null,algorithm=null;long card=0,revision=0;Instant at=null;var seen=new HashSet<String>();String k;
        while((k=field(p,Set.of("eventId","cardId","cardRevision","rating","reviewedAt","algorithmVersion"),seen))!=null)switch(k){
            case "eventId"->id=text(p,36);case "cardId"->card=number(p);case "cardRevision"->revision=number(p);case "rating"->rating=text(p,8);case "algorithmVersion"->algorithm=text(p,96);
            case "reviewedAt"->{String value=text(p,32);try{if(!value.endsWith("Z"))throw invalid();at=Instant.parse(value);}catch(DateTimeException e){throw invalid();}}
            default->throw invalid();
        }
        return new Entry(id,card,revision,rating,at,algorithm);
    }
    public static final class BatchReader extends JsonDeserializer<Batch>{
        public Batch deserialize(JsonParser p,DeserializationContext c)throws IOException{
            start(p);String v=null;List<Entry> rows=null;var seen=new HashSet<String>();String k;
            while((k=field(p,Set.of("version","events"),seen))!=null){if(k.equals("version"))v=text(p,64);else{array(p);rows=new ArrayList<>();while(p.nextToken()!=JsonToken.END_ARRAY){if(rows.size()>=MAX_EVENTS)throw invalid();rows.add(entry(p));}}}
            var result=new Batch(v,rows);finish(p);return result;
        }
    }
    public static final class CardsReader extends JsonDeserializer<Cards>{
        public Cards deserialize(JsonParser p,DeserializationContext c)throws IOException{
            start(p);String v=null;List<Long> ids=null;var seen=new HashSet<String>();String k;
            while((k=field(p,Set.of("version","cardIds"),seen))!=null){if(k.equals("version"))v=text(p,64);else{array(p);ids=new ArrayList<>();while(p.nextToken()!=JsonToken.END_ARRAY){if(ids.size()>=MAX_LOOKUP)throw invalid();ids.add(number(p));}}}
            var result=new Cards(v,ids);finish(p);return result;
        }
    }
    public static final class ReceiptsReader extends JsonDeserializer<Receipts>{
        public Receipts deserialize(JsonParser p,DeserializationContext c)throws IOException{
            start(p);String v=null;List<String> ids=null;var seen=new HashSet<String>();String k;
            while((k=field(p,Set.of("version","eventIds"),seen))!=null){if(k.equals("version"))v=text(p,64);else{array(p);ids=new ArrayList<>();while(p.nextToken()!=JsonToken.END_ARRAY){if(ids.size()>=MAX_LOOKUP)throw invalid();ids.add(text(p,36));}}}
            var result=new Receipts(v,ids);finish(p);return result;
        }
    }
    private OfflineReviewProtocol(){}
}
