package com.fragpicker.knowledge.claim;

import com.fasterxml.jackson.databind.*;
import com.fragpicker.knowledge.*;
import com.fragpicker.knowledge.segment.SegmentMapper;
import com.fragpicker.user.UserAccountMapper;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;

/** All callers hold a transaction; owner lock precedes jobs, units and claims. Never calls a model. */
@Service
@Profile("database")
@Transactional(propagation=Propagation.MANDATORY)
public class ClaimStore {
    private final ClaimMapper data;
    private final SegmentMapper segments;
    private final UserAccountMapper users;
    private final ObjectMapper json;
    public ClaimStore(ClaimMapper data,SegmentMapper segments,UserAccountMapper users,ObjectMapper json){
        this.data=data;this.segments=segments;this.users=users;
        this.json=json.copy().enable(com.fasterxml.jackson.core.JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES).enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    }
    public boolean lockOwner(long owner){var user=owner>0?users.lockById(owner):null;return user!=null && Boolean.TRUE.equals(user.getEnabled());}
    public String encode(Object value){try{return json.writeValueAsString(value);}catch(com.fasterxml.jackson.core.JsonProcessingException e){throw new IllegalArgumentException("Invalid claim JSON");}}
    public ClaimContent decode(String value){
        try{if(value==null || value.length()>32768)throw new IllegalArgumentException("Invalid stored claim");return json.readValue(value,ClaimContent.class);}
        catch(com.fasterxml.jackson.core.JsonProcessingException e){throw new IllegalStateException("Invalid stored claim");}
    }
    public JsonNode metadata(String value){try{return value==null?null:json.readTree(value);}catch(com.fasterxml.jackson.core.JsonProcessingException e){throw new IllegalStateException("Invalid claim metadata");}}
    public String key(ClaimContent content){
        try{return HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(encode(content).getBytes(StandardCharsets.UTF_8)));}
        catch(java.security.NoSuchAlgorithmException impossible){throw new IllegalStateException(impossible);}
    }
    public static long rangeEnd(ClaimMapper.Source source){return source.endMs()>source.startMs()?source.endMs():Math.addExact(source.startMs(),1);}
    public long unit(long owner,long video,ClaimMapper.Source source,String origin){
        data.segment(owner,video,source.startMs(),rangeEnd(source),origin);long id=data.inserted();data.evidence(owner,id,source);return id;
    }
    public boolean current(ClaimMapper.Row row,ClaimMapper.Source source){return source!=null && source.digest()!=null && source.text()!=null && source.startMs()==row.startMs() && source.endMs()==row.endMs()
        && source.digest().equals(row.sourceHash()) && source.text().contains(row.evidenceQuote());}
    public void project(long owner,long video,EnrichmentResult.ClaimExtraction extraction,List<KnowledgeSample> supplied,String model){
        if(extraction==null)return;
        if(!lockOwner(owner) || data.video(owner,video)==null)throw new IllegalStateException("Missing claim owner/source");
        int created=0,retained=0,excluded=0;
        for(var content:extraction.items()){
            var sample=supplied.stream().filter(s->s.sourceKind().equals(content.sourceKind()) && s.sourceOrdinal()==content.sourceOrdinal()).findFirst().orElseThrow(()->new IllegalArgumentException("Claim outside supplied evidence"));
            var source=data.source(owner,video,content.sourceKind(),content.sourceOrdinal());
            if(source==null || !source.sample().equals(sample) || !source.text().contains(content.quote()))throw new IllegalArgumentException("Claim evidence changed");
            if(data.excluded(owner,video,source.startMs(),rangeEnd(source))>0){excluded++;continue;}
            String key=key(content);if(data.byKey(owner,video,key)!=null){retained++;continue;}
            long segment=unit(owner,video,source,"AI_CLAIM");
            data.insert(owner,video,segment,key,encode(content),"",content.quote(),source,"AI",model,false);created++;
        }
        String meta=encode(Map.of("version","EXTRACTIVE_V1","scope","SAMPLED_DIRECT_EVIDENCE","samplesUsed",supplied.size(),"sampleMaxCharacters",500,
            "candidates",extraction.items().size(),"created",created,"retained",retained,"excludedDeletedUnits",excluded,"model",model));
        if(data.extraction(owner,video,meta)!=1)throw new IllegalStateException("Missing claim extraction metadata");
    }
    public void beforeSegmentDelete(long owner,long segment){
        var row=segments.get(owner,segment);
        if(row!=null && (row.sourceOrigin().equals("AI_CLAIM") || data.segmentClaims(owner,segment)>0))data.exclude(owner,row.fragmentId(),row.startMs(),row.endMs());
    }
}
