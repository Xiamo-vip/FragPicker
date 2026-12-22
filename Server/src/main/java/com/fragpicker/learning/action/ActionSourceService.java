package com.fragpicker.learning.action;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fragpicker.knowledge.segment.SegmentMapper;
import com.fragpicker.review.ReviewDraftSourceMapper;
import com.fragpicker.user.UserAccountMapper;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;
import static com.fragpicker.learning.action.ActionRules.*;

@Service
@Profile("database")
public class ActionSourceService {
    public static final String VERSION="ACTION_SOURCE_V1",SCOPE="MAX_3_TRANSCRIPT_3_OCR_500_CHARS_NOT_EXHAUSTIVE";
    public record Preview(long segmentId,long fragmentId,long segmentRevision,long startMs,long endMs,String title,
        String version,String scope,String evidenceStatus,List<ReviewDraftSourceMapper.Source> sources,int invalidExcluded,
        boolean confirmationRequired,String semanticSupport,String inputFingerprint){
        public Preview{sources=List.copyOf(sources);}
        @Override public String toString(){return "ActionSourcePreview[segment="+segmentId+"]";}
    }
    private record Snapshot(long owner,String version,long segment,long video,long revision,long start,long end,String title,List<ReviewDraftSourceMapper.Source> rows){
        @Override public String toString(){return "ActionSourceSnapshot[REDACTED]";}
    }
    private final SegmentMapper segments;private final ReviewDraftSourceMapper evidence;private final UserAccountMapper users;private final ObjectMapper json;
    public ActionSourceService(SegmentMapper segments,ReviewDraftSourceMapper evidence,UserAccountMapper users,ObjectMapper json){this.segments=segments;this.evidence=evidence;this.users=users;this.json=json;}
    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ,timeout=15)
    public Preview preview(long owner,long id){
        enabled(owner);positive(id);var s=segments.get(owner,id);if(s==null)throw fail(HttpStatus.NOT_FOUND,"ACTION_SOURCE_UNAVAILABLE","知识片段不可用");
        var rows=evidence.current(owner,s.fragmentId(),s.startMs(),s.endMs());var selected=new ArrayList<ReviewDraftSourceMapper.Source>();var counts=new HashMap<String,Integer>();int invalid=0;
        for(var source:rows){
            if(!valid(source)){invalid++;continue;}
            int n=counts.getOrDefault(source.sourceKind(),0);counts.put(source.sourceKind(),n+1);if(n<3)selected.add(source);
        }
        String title=s.title();try{if(title==null || !meaningful(title))title="未命名视频";else{title=title.substring(0,title.offsetByCodePoints(0,Math.min(200,title.codePointCount(0,title.length()))));text(title,200,false);}}catch(RuntimeException invalidTitle){title="未命名视频";}
        String hash=hash(new Snapshot(owner,VERSION,s.id(),s.fragmentId(),s.revision(),s.startMs(),s.endMs(),title,rows));
        return new Preview(s.id(),s.fragmentId(),s.revision(),s.startMs(),s.endMs(),title,VERSION,SCOPE,selected.isEmpty()?"INSUFFICIENT":"AVAILABLE",selected,invalid,true,"NOT_ASSESSED",hash);
    }
    void enabled(long owner){var u=owner>0?users.selectById(owner):null;if(u==null || !Boolean.TRUE.equals(u.getEnabled()))throw fail(HttpStatus.UNAUTHORIZED,"SESSION_INVALID","请重新登录");}
    private boolean valid(ReviewDraftSourceMapper.Source s){try{
        if(!Set.of("OCR","TRANSCRIPT").contains(s.sourceKind()) || s.sourceOrdinal()<0 || s.startMs()<0 || s.endMs()<s.startMs() || s.sourceKind().equals("OCR") && (s.startMs()!=s.endMs() || s.sourceOrdinal()!=s.startMs()))return false;
        fingerprint(s.sourceHash());text(s.text(),500,false);return meaningful(s.text());
    }catch(RuntimeException e){return false;}}
    String hash(Object object){try{return HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(json.writeValueAsString(object).getBytes(StandardCharsets.UTF_8)));}
        catch(java.security.NoSuchAlgorithmException | com.fasterxml.jackson.core.JsonProcessingException e){throw new IllegalStateException("Action fingerprint failed");}}
}
