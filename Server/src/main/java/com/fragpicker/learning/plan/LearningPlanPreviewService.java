package com.fragpicker.learning.plan;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fragpicker.common.api.ApiException;
import com.fragpicker.knowledge.claim.ClaimMapper;
import com.fragpicker.learning.topic.TopicMapper;
import com.fragpicker.review.*;
import com.fragpicker.user.UserAccountMapper;
import java.nio.charset.StandardCharsets;
import java.time.*;
import java.util.*;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;
import static com.fragpicker.learning.plan.LearningPlan.*;

@Service
@Profile("database")
public class LearningPlanPreviewService {
    private final PlanSourceMapper data;private final TopicMapper topics;private final UserAccountMapper users;
    private final ReviewDraftSourceMapper evidence;private final ClaimMapper claims;private final ReviewCardMapper cards;private final ReviewCardService cardService;
    private final ObjectMapper json;private final Clock clock;
    public LearningPlanPreviewService(PlanSourceMapper data,TopicMapper topics,UserAccountMapper users,ReviewDraftSourceMapper evidence,
            ClaimMapper claims,ReviewCardMapper cards,ReviewCardService cardService,ObjectMapper json,Clock clock) {
        this.data=data;this.topics=topics;this.users=users;this.evidence=evidence;this.claims=claims;this.cards=cards;this.cardService=cardService;this.json=json;this.clock=clock;
    }
    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ,timeout=30)
    public Draft preview(long owner,Request raw) {
        var account=owner>0?users.selectById(owner):null;
        if(account==null || !Boolean.TRUE.equals(account.getEnabled()))throw fail(HttpStatus.UNAUTHORIZED,"SESSION_INVALID","请重新登录");
        Request input=normalize(raw);
        var topic=topics.get(owner,input.topicId());if(topic==null)throw fail(HttpStatus.NOT_FOUND,"TOPIC_UNAVAILABLE","专题不可用");
        var videos=data.videos(owner,input.topicId(),input.videoIds());bounded(videos,50);
        if(!input.videoIds().isEmpty() && !new HashSet<>(input.videoIds()).equals(new HashSet<>(videos.stream().map(PlanSourceMapper.Video::id).toList())))
            throw fail(HttpStatus.NOT_FOUND,"PLAN_SOURCE_UNAVAILABLE","所选视频不在当前专题或不可用");
        for(long id:input.requiredConceptIds())if(data.concept(owner,id)==null)throw fail(HttpStatus.NOT_FOUND,"PLAN_CONCEPT_UNAVAILABLE","所选概念不可用");
        var issues=new ArrayList<Issue>();
        if(videos.isEmpty())issues.add(new Issue("NO_TOPIC_VIDEOS",null,null,"当前专题没有视频，未生成虚构学习资料"));
        var ids=videos.stream().map(PlanSourceMapper.Video::id).toList();
        var candidates=ids.isEmpty()?List.<PlanSourceMapper.Candidate>of():data.candidates(owner,ids);bounded(candidates,120);
        var mentions=ids.isEmpty()?List.<PlanSourceMapper.Mention>of():data.mentions(owner,ids);bounded(mentions,1024);
        var cache=new HashMap<String,ClaimMapper.Source>();var checkedMentions=new ArrayList<PlanSourceMapper.Mention>();
        for(var mention:mentions)if(current(owner,mention.fragmentId(),mention.sourceKind(),mention.sourceOrdinal(),mention.startMs(),mention.endMs(),mention.content(),cache)!=null)checkedMentions.add(mention);
        var materials=new ArrayList<Material>();
        for(var candidate:candidates) {
            var video=videos.stream().filter(v->v.id()==candidate.fragmentId()).findFirst().orElseThrow();
            if(candidate.startMs()<0 || candidate.endMs()<candidate.startMs() || video.durationMs()!=null && video.durationMs()>0 && candidate.endMs()>video.durationMs()) {
                issues.add(new Issue("INVALID_SOURCE_RANGE",candidate.sourceKey(),null,"来源时间不在有效范围内，请先核对原片"));continue;
            }
            List<ReviewDraftSourceMapper.Source> sources;
            if(candidate.segmentId()!=null)sources=sample(evidence.current(owner,candidate.fragmentId(),candidate.startMs(),candidate.endMs()));
            else {
                var source=current(owner,candidate.fragmentId(),candidate.sourceKind(),candidate.sourceOrdinal(),candidate.startMs(),candidate.endMs(),candidate.content(),cache);
                sources=source==null?List.of():List.of(new ReviewDraftSourceMapper.Source(source.sourceKind(),source.sourceOrdinal(),source.startMs(),source.endMs(),source.text(),source.digest(),source.truncated()));
            }
            if(sources.isEmpty()){issues.add(new Issue("SOURCE_EVIDENCE_UNAVAILABLE",candidate.sourceKey(),null,"当前无有效转写/OCR依据，或索引摘录已过期"));continue;}
            var concepts=new TreeMap<Long,Concept>();
            for(var mention:checkedMentions)if(mention.fragmentId()==candidate.fragmentId() && contained(candidate.startMs(),candidate.endMs(),mention.startMs(),mention.endMs()))concepts.put(mention.id(),new Concept(mention.id(),mention.name()));
            if(concepts.size()>256)throw tooLarge();
            Quiz quiz=null;
            if(candidate.segmentId()!=null)for(var card:cards.page(owner,candidate.segmentId(),null,4)) {
                var detail=cardService.get(owner,card.id());if(detail.evidenceStatus().equals("CURRENT")){quiz=new Quiz(card.id(),card.revision(),card.kind(),card.question());break;}
            }
            if(!video.status().equals("READY"))issues.add(new Issue("VIDEO_PROCESSING_INCOMPLETE",candidate.sourceKey(),null,"视频整理尚未完成，本片段仅使用当前可核对的原文/OCR"));
            materials.add(new Material(candidate.sourceKey(),candidate.segmentId(),candidate.fragmentId(),candidate.startMs(),candidate.endMs(),candidate.sourceVersion(),candidate.title(),List.copyOf(concepts.values()),sources,quiz));
        }
        for(var v:videos)if(candidates.stream().noneMatch(c->c.fragmentId()==v.id()))issues.add(new Issue("VIDEO_WITHOUT_TIMED_SOURCE",null,null,"视频 "+v.id()+" 没有已保存时间片段或现有转写/OCR索引，请先整理或标记"));
        var conceptIds=materials.stream().flatMap(m->m.concepts().stream()).map(Concept::id).distinct().sorted().toList();bounded(conceptIds,256);
        var edges=conceptIds.isEmpty()?List.<PlanSourceMapper.Edge>of():data.prerequisites(owner,conceptIds);bounded(edges,256);
        var prerequisites=new ArrayList<Prerequisite>();
        for(var edge:edges) {
            var source=current(owner,edge.fragmentId(),edge.sourceKind(),edge.sourceOrdinal(),edge.startMs(),edge.endMs(),edge.content(),cache);
            if(source==null){issues.add(new Issue("RELATION_EVIDENCE_UNAVAILABLE",null,edge.targetId(),"前置关系的原文依据已变化，未使用该关系安排顺序"));continue;}
            prerequisites.add(new Prerequisite(edge.sourceId(),edge.targetId(),edge.fragmentId(),edge.sourceKind(),edge.sourceOrdinal(),edge.startMs(),edge.endMs(),edge.content(),source.digest(),edge.origin(),edge.revision()));
        }
        var draft=new LearningPlanEngine().build(input,topic.name(),topic.revision(),materials,prerequisites,issues);
        // Include bounded omitted candidates too: a later source change must not silently validate an old choice.
        if(encode(draft).length()>750_000)throw tooLarge();
        return draft.fingerprint(hash(List.of(owner,draft,candidates,videos)));
    }
    Request normalize(Request r) {
        if(r==null || r.topicId()==null || r.topicId()<1 || r.days()==null || r.days()<1 || r.days()>28 || r.dailyMinutes()==null || r.dailyMinutes()<1 || r.dailyMinutes()>240)throw invalid();
        String goal=text(r.goal(),500);LocalDate start=r.startDate()==null?LocalDate.now(clock.withZone(ZoneId.of("Asia/Shanghai"))):r.startDate();
        if(start.getYear()<1000 || start.getYear()>9999 || start.plusDays(r.days()-1).getYear()>9999)throw invalid();
        return new Request(r.topicId(),goal,r.days(),r.dailyMinutes(),start,ids(r.videoIds(),50),ids(r.requiredConceptIds(),32));
    }
    private List<Long> ids(List<Long> values,int limit) {
        if(values==null)return List.of();if(values.size()>limit || values.stream().anyMatch(x->x==null || x<1) || new HashSet<>(values).size()!=values.size())throw invalid();return values.stream().sorted().toList();
    }
    static String text(String value,int max) {
        if(value==null)throw invalid();String s=value.strip();
        if(s.codePointCount(0,s.length())>max || s.codePoints().anyMatch(c->Character.isISOControl(c) || Character.getType(c)==Character.SURROGATE)
            || s.codePoints().noneMatch(c->!Character.isWhitespace(c) && !Character.isSpaceChar(c) && Character.getType(c)!=Character.FORMAT))throw invalid();return s;
    }
    private List<ReviewDraftSourceMapper.Source> sample(List<ReviewDraftSourceMapper.Source> rows) {
        var counts=new HashMap<String,Integer>();return rows.stream().filter(this::valid).filter(s->{int count=counts.getOrDefault(s.sourceKind(),0);counts.put(s.sourceKind(),count+1);return count<3;}).toList();
    }
    private boolean valid(ReviewDraftSourceMapper.Source s) {
        if(s.startMs()<0 || s.endMs()<s.startMs() || s.sourceOrdinal()<0 || !Set.of("OCR","TRANSCRIPT").contains(s.sourceKind()) || s.sourceHash()==null || !s.sourceHash().matches("[a-f0-9]{64}"))return false;
        try{return !s.text().isBlank() && s.text().codePointCount(0,s.text().length())<=500 && s.text().codePoints().noneMatch(c->Character.getType(c)==Character.SURROGATE || Character.isISOControl(c) && c!='\n' && c!='\r' && c!='\t');}catch(Exception e){return false;}
    }
    private ClaimMapper.Source current(long owner,long video,String kind,long ordinal,long start,long end,String quote,Map<String,ClaimMapper.Source> cache) {
        String key=video+":"+kind+":"+ordinal+":"+quote;
        if(!cache.containsKey(key))cache.put(key,claims.sourceWindow(owner,video,kind,ordinal,quote));
        var s=cache.get(key);
        return s!=null && s.startMs()==start && s.endMs()==end && quote!=null && !quote.isBlank() && s.text().contains(quote)
            && valid(new ReviewDraftSourceMapper.Source(s.sourceKind(),s.sourceOrdinal(),s.startMs(),s.endMs(),s.text(),s.digest(),s.truncated()))?s:null;
    }
    private boolean contained(long start,long end,long a,long b){return a==b?a>=start && (start==end?a==start:a<end):a>=start && b<=end;}
    String encode(Object value){try{return json.writeValueAsString(value);}catch(com.fasterxml.jackson.core.JsonProcessingException e){throw new IllegalStateException("Learning plan encoding failed");}}
    Request decode(String value){try{return json.readValue(value,Request.class);}catch(com.fasterxml.jackson.core.JsonProcessingException e){throw new IllegalStateException("Learning plan request invalid");}}
    String hash(Object value){try{return HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(encode(value).getBytes(StandardCharsets.UTF_8)));}catch(java.security.NoSuchAlgorithmException e){throw new IllegalStateException(e);}}
    private void bounded(List<?> rows,int max){if(rows.size()>max)throw tooLarge();}
    private ApiException tooLarge(){return fail(HttpStatus.PAYLOAD_TOO_LARGE,"PLAN_SCOPE_TOO_LARGE","请明确选择较小的视频范围，再生成有依据的计划");}
    static ApiException invalid(){return fail(HttpStatus.BAD_REQUEST,"INVALID_LEARNING_PLAN","请检查专题、目标、日期、天数、时长和来源范围");}
    static ApiException fail(HttpStatus status,String code,String message){return new ApiException(status,code,message);}
}
