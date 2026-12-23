package com.fragpicker.learning.report;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.*;
import java.util.*;
import org.springframework.stereotype.Component;

/** Only aggregate numbers/dates and fixed interpretations are persisted; video ranking IDs are hashed, never cached. */
@Component
public final class ReportSnapshot {
    public static final String VERSION="PERIODIC_REPORT_FACTS_V1";
    public record Safe(String version,String factsVersion,String period,LocalDate startDate,LocalDate endExclusive,String businessZone,
        boolean provisional,String scope,GrowthFactsService.Counts counts,GrowthFactsService.Ratio collectedReviewCohort,
        GrowthFactsService.Ratio duplicateResourceSubmissions,List<GrowthFactsService.Day> days,List<GrowthFactsService.Unavailable> unavailable){}
    public record Capture(String text,String fingerprint,Instant observedAt){@Override public String toString(){return "ReportCapture[REDACTED]";}}
    private final ObjectMapper json;
    public ReportSnapshot(ObjectMapper json){this.json=json.copy().disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS).enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION).enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS);}
    public Capture capture(GrowthFactsService.Facts f){
        var safe=new Safe(VERSION,f.version(),f.period(),f.startDate(),f.endExclusive(),f.businessZone(),f.provisional(),f.scope(),f.counts(),f.collectedReviewCohort(),f.duplicateResourceSubmissions(),f.days(),f.unavailable());
        String text=encode(safe);if(text.getBytes(StandardCharsets.UTF_8).length>262144)throw new IllegalArgumentException("Report snapshot too large");
        return new Capture(text,hash(encode(List.of(safe,f.mostReviewedVideos()))),f.observedAt());
    }
    public String status(String text,String fingerprint,Capture current){
        if(text==null || fingerprint==null || !fingerprint.matches("[a-f0-9]{64}") || text.getBytes(StandardCharsets.UTF_8).length>262144)return "INVALID_SNAPSHOT";
        try{var n=json.readTree(text);var fresh=json.readTree(current.text());
            if(!n.isObject() || !n.path("version").asText().equals(VERSION) || !keys(n).equals(keys(fresh)))return "INVALID_SNAPSHOT";
            return fingerprint.equals(current.fingerprint()) && n.equals(fresh)?"CURRENT":"STALE";
        }catch(Exception e){return "INVALID_SNAPSHOT";}
    }
    private static Set<String> keys(JsonNode node){var keys=new HashSet<String>();node.fieldNames().forEachRemaining(keys::add);return keys;}
    String encode(Object value){try{return json.writeValueAsString(value);}catch(com.fasterxml.jackson.core.JsonProcessingException e){throw new IllegalArgumentException("Invalid report snapshot",e);}}
    static String hash(String text){try{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));}catch(java.security.NoSuchAlgorithmException e){throw new IllegalStateException(e);}}
    static LocalDate anchor(LocalDate start){return start.isBefore(LocalDate.of(1970,1,1))?LocalDate.of(1970,1,1):start;}
}
