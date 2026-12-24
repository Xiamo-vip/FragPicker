package com.fragpicker.offline;

import com.fasterxml.jackson.core.*;
import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
import com.fragpicker.common.api.ApiException;
import java.io.IOException;
import java.util.*;
import org.springframework.http.HttpStatus;

public final class OfflinePackageProtocol {
    public static final String VERSION="OFFLINE_TOPIC_V1";
    public static final String CLIP_VERSION="OFFLINE_TOPIC_CLIPS_V2";
    public static String version(Selection s){return s.clipSegmentIds().isEmpty()?VERSION:CLIP_VERSION;}
    @JsonDeserialize(using=SelectionReader.class)
    public record Selection(long topicId,boolean includeImages,@com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_EMPTY) List<Long> clipSegmentIds){
        public Selection(long topicId,boolean includeImages){this(topicId,includeImages,List.of());}
        public Selection{if(topicId<1 || clipSegmentIds==null || clipSegmentIds.size()>8 || clipSegmentIds.stream().anyMatch(x->x==null || x<1) || new HashSet<>(clipSegmentIds).size()!=clipSegmentIds.size())throw invalid();clipSegmentIds=clipSegmentIds.stream().sorted().toList();}
    }
    @JsonDeserialize(using=RequestReader.class)
    public record Request(String version,String requestKey,Selection selection,String expectedFingerprint,boolean confirmed){
        public Request{checkVersion(version);uuid(requestKey);if(selection==null || !version.equals(OfflinePackageProtocol.version(selection)) || !hash(expectedFingerprint) || !confirmed)throw invalid();}
        @Override public String toString(){return "OfflinePackageRequest[REDACTED]";}
    }
    @JsonDeserialize(using=RevisionReader.class)
    public record Revision(long expectedRevision,boolean confirmed){public Revision{if(expectedRevision<1 || expectedRevision==Long.MAX_VALUE || !confirmed)throw invalid();}}
    @JsonDeserialize(using=KnownReader.class)
    public record Known(String version,List<String> knownResources){
        public Known{checkVersion(version);if(knownResources==null || knownResources.size()>4096 || knownResources.stream().anyMatch(x->!hash(x)) || new HashSet<>(knownResources).size()!=knownResources.size())throw invalid();knownResources=List.copyOf(knownResources);}
        @Override public String toString(){return "OfflineResourceLookup[REDACTED]";}
    }
    public static void checkVersion(String s){if(!VERSION.equals(s) && !CLIP_VERSION.equals(s))throw invalid();}
    public static boolean hash(String s){return s!=null && s.matches("[a-f0-9]{64}");}
    public static void uuid(String s){try{if(s==null || s.length()!=36 || !UUID.fromString(s).toString().equals(s))throw invalid();}catch(RuntimeException e){throw invalid();}}
    public static ApiException invalid(){return error(HttpStatus.BAD_REQUEST,"OFFLINE_INVALID_REQUEST");}
    public static ApiException error(HttpStatus status,String code){return new ApiException(status,code,"请核对专题范围、包版本、确认状态和资源标识");}
    static void start(JsonParser p){p.enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION);if(p.currentToken()!=JsonToken.START_OBJECT)throw invalid();}
    static String field(JsonParser p,Set<String> allowed,Set<String> seen)throws IOException{var t=p.nextToken();if(t==JsonToken.END_OBJECT){if(!seen.equals(allowed))throw invalid();return null;}if(t!=JsonToken.FIELD_NAME || !allowed.contains(p.currentName()) || !seen.add(p.currentName()))throw invalid();String name=p.currentName();if(p.nextToken()==null)throw invalid();return name;}
    static String text(JsonParser p,int max)throws IOException{if(p.currentToken()!=JsonToken.VALUE_STRING || p.getTextLength()>max)throw invalid();return p.getText();}
    static long number(JsonParser p)throws IOException{if(p.currentToken()!=JsonToken.VALUE_NUMBER_INT)throw invalid();return p.getLongValue();}
    static boolean bool(JsonParser p){if(p.currentToken()!=JsonToken.VALUE_TRUE && p.currentToken()!=JsonToken.VALUE_FALSE)throw invalid();return p.currentToken()==JsonToken.VALUE_TRUE;}
    static void finish(JsonParser p)throws IOException{if(p.getParsingContext().inRoot() && p.nextToken()!=null)throw invalid();}
    static Selection selection(JsonParser p)throws IOException{
        start(p);long topic=0;boolean images=false;List<Long> clips=List.of();var seen=new HashSet<String>();
        while(p.nextToken()!=JsonToken.END_OBJECT){
            if(p.currentToken()!=JsonToken.FIELD_NAME || !Set.of("topicId","includeImages","clipSegmentIds").contains(p.currentName()) || !seen.add(p.currentName()))throw invalid();
            String k=p.currentName();p.nextToken();switch(k){
                case "topicId"->topic=number(p);case "includeImages"->images=bool(p);
                case "clipSegmentIds"->{if(p.currentToken()!=JsonToken.START_ARRAY)throw invalid();var ids=new ArrayList<Long>();while(p.nextToken()!=JsonToken.END_ARRAY){if(ids.size()>=8)throw invalid();ids.add(number(p));}if(ids.isEmpty())throw invalid();clips=ids;}
                default->throw invalid();
            }
        }
        if(!seen.containsAll(Set.of("topicId","includeImages")))throw invalid();return new Selection(topic,images,clips);
    }
    public static final class SelectionReader extends JsonDeserializer<Selection>{public Selection deserialize(JsonParser p,DeserializationContext c)throws IOException{var value=selection(p);finish(p);return value;}}
    public static final class RequestReader extends JsonDeserializer<Request>{public Request deserialize(JsonParser p,DeserializationContext c)throws IOException{start(p);String version=null,key=null,fingerprint=null;Selection selection=null;boolean confirmed=false;var seen=new HashSet<String>();String k;while((k=field(p,Set.of("version","requestKey","selection","expectedFingerprint","confirmed"),seen))!=null)switch(k){case "version"->version=text(p,64);case "requestKey"->key=text(p,36);case "selection"->selection=selection(p);case "expectedFingerprint"->fingerprint=text(p,64);case "confirmed"->confirmed=bool(p);default->throw invalid();}var result=new Request(version,key,selection,fingerprint,confirmed);finish(p);return result;}}
    public static final class RevisionReader extends JsonDeserializer<Revision>{public Revision deserialize(JsonParser p,DeserializationContext c)throws IOException{start(p);long revision=0;boolean confirmed=false;var seen=new HashSet<String>();String k;while((k=field(p,Set.of("expectedRevision","confirmed"),seen))!=null){if(k.equals("expectedRevision"))revision=number(p);else confirmed=bool(p);}var result=new Revision(revision,confirmed);finish(p);return result;}}
    public static final class KnownReader extends JsonDeserializer<Known>{public Known deserialize(JsonParser p,DeserializationContext c)throws IOException{start(p);String version=null;List<String> ids=null;var seen=new HashSet<String>();String k;while((k=field(p,Set.of("version","knownResources"),seen))!=null){if(k.equals("version"))version=text(p,64);else{if(p.currentToken()!=JsonToken.START_ARRAY)throw invalid();ids=new ArrayList<>();while(p.nextToken()!=JsonToken.END_ARRAY){if(ids.size()>=4096)throw invalid();ids.add(text(p,64));}}}var result=new Known(version,ids);finish(p);return result;}}
    private OfflinePackageProtocol(){}
}
