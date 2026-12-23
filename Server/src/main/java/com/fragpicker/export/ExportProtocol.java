package com.fragpicker.export;

import com.fasterxml.jackson.core.*;
import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
import com.fragpicker.common.api.ApiException;
import java.util.*;
import org.springframework.http.HttpStatus;

public final class ExportProtocol {
 public static final String VERSION="PORTABLE_KNOWLEDGE_V1";
 @JsonDeserialize(using=SelectionReader.class)
 public record Selection(String scope,List<Long> ids,boolean includeImages) {
  public Selection {if(scope==null || !Set.of("VIDEO","SEGMENTS","TOPIC","LIBRARY").contains(scope) || ids==null || ids.size()>200 || ids.stream().anyMatch(x->x==null || x<1) || new HashSet<>(ids).size()!=ids.size() || (scope.equals("LIBRARY")?!ids.isEmpty():ids.isEmpty()) || scope.equals("TOPIC") && ids.size()!=1)throw invalid();ids=ids.stream().sorted().toList();}
  @Override public String toString(){return "ExportSelection[scope="+scope+"]";}
 }
 @JsonDeserialize(using=RequestReader.class)
 public record Request(String requestKey,Selection selection,String format,String expectedFingerprint,boolean confirmed) {
  public Request {uuid(requestKey);if(selection==null || !formats().contains(format) || !hash(expectedFingerprint) || !confirmed)throw invalid();}
  @Override public String toString(){return "ExportRequest[REDACTED]";}
 }
 @JsonDeserialize(using=CancelReader.class)
 public record Cancel(long expectedRevision,boolean confirmed){public Cancel{if(expectedRevision<1 || !confirmed)throw invalid();}}
 public static Set<String> formats(){return Set.of("JSON","MARKDOWN","OBSIDIAN_ZIP");}
 public static String uuid(String s){try{if(!UUID.fromString(s).toString().equals(s))throw invalid();return s;}catch(RuntimeException e){throw invalid();}}
 public static boolean hash(String s){return s!=null && s.matches("[a-f0-9]{64}");}
 public static ApiException invalid(){return error(HttpStatus.BAD_REQUEST,"INVALID_EXPORT_REQUEST");}
 public static ApiException error(HttpStatus status,String code){return new ApiException(status,code,"请核对导出范围、当前内容版本和确认状态");}
 static JsonNode fields(JsonParser p,Set<String> allowed)throws java.io.IOException {
  p.enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION);var n=p.getCodec().readTree(p);if(!(n instanceof JsonNode j) || !j.isObject())throw JsonMappingException.from(p,"Invalid export object");var keys=new HashSet<String>();j.fieldNames().forEachRemaining(keys::add);if(!keys.equals(allowed))throw JsonMappingException.from(p,"Invalid export fields");return j;
 }
 static String text(JsonNode j,String k){var v=j.get(k);if(v==null || !v.isTextual())throw invalid();return v.textValue();}
 static long number(JsonNode n){if(n==null || !n.isIntegralNumber() || !n.canConvertToLong())throw invalid();return n.longValue();}
 static boolean bool(JsonNode j,String k){var v=j.get(k);if(v==null || !v.isBoolean())throw invalid();return v.booleanValue();}
 static Selection selection(JsonNode j){var keys=new HashSet<String>();if(!j.isObject())throw invalid();j.fieldNames().forEachRemaining(keys::add);if(!keys.equals(Set.of("scope","ids","includeImages")) || !j.get("ids").isArray())throw invalid();var ids=new ArrayList<Long>();for(var id:j.get("ids"))ids.add(number(id));return new Selection(text(j,"scope"),ids,bool(j,"includeImages"));}
 public static final class SelectionReader extends JsonDeserializer<Selection>{public Selection deserialize(JsonParser p,DeserializationContext c)throws java.io.IOException {return selection(fields(p,Set.of("scope","ids","includeImages")));}}
 public static final class RequestReader extends JsonDeserializer<Request>{public Request deserialize(JsonParser p,DeserializationContext c)throws java.io.IOException {var j=fields(p,Set.of("requestKey","selection","format","expectedFingerprint","confirmed"));return new Request(text(j,"requestKey"),selection(j.get("selection")),text(j,"format"),text(j,"expectedFingerprint"),bool(j,"confirmed"));}}
 public static final class CancelReader extends JsonDeserializer<Cancel>{public Cancel deserialize(JsonParser p,DeserializationContext c)throws java.io.IOException {var j=fields(p,Set.of("expectedRevision","confirmed"));return new Cancel(number(j.get("expectedRevision")),bool(j,"confirmed"));}}
 private ExportProtocol(){}
}
