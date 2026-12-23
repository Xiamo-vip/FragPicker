package com.fragpicker.learning.report;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.*;
import java.math.*;
import java.time.*;
import java.time.temporal.ChronoUnit;
import java.util.*;

/** Model selects bounded observations/advice; only trusted server facts produce displayed numbers and prose. */
public final class ReportInterpretation {
    public static final String VERSION="REPORT_INTERPRETATION_V1";
    private static final List<String> CODES=List.of("COLLECTIONS","SAVED_SEGMENTS","REVIEWS","RATINGS","PRACTICE","ACTIVITY","COLLECTED_REVIEW_RATIO","DUPLICATE_RESOURCE_RATIO","UNAVAILABLE_METRICS");
    private static final Map<String,String> METRICS=Map.of("VIDEO_OPENS","视频打开次数","WATCH_DURATION_MS","真实观看时长","MOST_WATCHED_VIDEOS","最常观看视频","REVIEW_COMPLETION_RATE","历史复习完成率","KNOWLEDGE_MASTERY","客观掌握程度","HISTORICAL_INTEREST_DISTRIBUTION","历史兴趣变化");
    private static final Map<String,String> ADVICE=Map.of(
        "RECALL_SAVED","可在复习页核对已有卡片，安排一次短时回忆；这只是建议，不代表已完成复习。",
        "PRACTICE_ONE","可选择一个已保存片段，在实践任务页核对来源后制定小任务并记录结果；不会自动创建或完成任务。",
        "CHECK_DUPLICATES","可先核对相同资源的重复提交，再决定是否保留；不能据此认定语义知识重复。",
        "REVISIT_AGAIN","可优先核对选择过“忘记了”的卡片并回看依据；自评次数不是客观遗忘率。",
        "SAVE_KEY_SEGMENTS","可从已有收藏中手动保存重点片段，便于之后检索；没有保存片段不代表没有学习。",
        "START_COLLECTION","可先主动收藏与学习目标有关的资料，再核对来源；空统计不代表缺少能力。",
        "REVIEW_PRACTICE_RESULT","可在实践任务页回顾自报结果与适用条件；完成记录本身不能证明熟练或掌握。");
    public record Option(String code,String description){}
    public record Catalog(String version,long reportId,long revision,List<Option> observations,List<Option> suggestions,List<String> comparisonMetrics){
        public Catalog{observations=List.copyOf(observations);suggestions=List.copyOf(suggestions);comparisonMetrics=List.copyOf(comparisonMetrics);}
        @Override public String toString(){return "ReportInterpretationCatalog[REDACTED]";}
    }
    public record Result(String version,String markdown,int reports,int comparisons,String validation){
        @Override public String toString(){return "ReportInterpretationResult[REDACTED]";}
    }
    private final ObjectMapper json;
    public ReportInterpretation(ObjectMapper json){this.json=json.copy().enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION).enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);}
    public Catalog catalog(PeriodicReportToolReader.View v){
        validate(v);var observations=CODES.stream().map(c->new Option(c,observation(v,c))).toList();var suggestions=ADVICE.entrySet().stream().filter(e->eligible(v,e.getKey())).sorted(Map.Entry.comparingByKey()).map(e->new Option(e.getKey(),e.getValue())).toList();
        return new Catalog(VERSION,v.reportId(),v.reportRevision(),observations,suggestions,List.of("COLLECTIONS","SAVED_SEGMENTS","REVIEW_EVENTS","REVIEWED_CARDS","PRACTICE_COMPLETIONS","ACTIVE_DAYS"));
    }
    public String instructions(Collection<PeriodicReportToolReader.View> reports){
        var ids=reports.stream().map(v->{validate(v);return Map.of("reportId",v.reportId(),"revision",v.reportRevision());}).toList();
        if(ids.isEmpty() || ids.size()>3)throw invalid();
        try{return """
            本轮已进入REPORT_INTERPRETATION_V1结构化报告解读模式，以下规则覆盖普通Markdown输出规则。仅分析本轮结构化读取的报告，不能输出任意总结、数字、因果、能力判断或自由文字。
            只输出JSON对象，恰好含reports和comparisons两个数组，不用Markdown围栏。reports必须逐一包含全部下列报告，不重复、不缺少。每项恰好有reportId、revision、observations、suggestions。
            observations为1到9个不重复的catalog.observations代码，选择与用户问题有关的重点；suggestions为0到3个不重复的本报告catalog.suggestions代码，仅选择适用建议。不输出数字数值或改写说明，服务端会插入真实值和解释。
            comparisons为0到3项，每项恰好含earlierReportId、laterReportId、metric。仅可比较本轮同类型、均已结束且自然日期相邻的两期；metric只能来自comparisonMetrics。不填写差值、增幅或方向，服务端计算。未结束或不可比时comparisons为空。
            本模式不会执行任务或证明用户能力，不混入其他视频、资料引用、URL或自由文本；其他话题可在下一轮单独询问。所需报告ID和版本：
            """+json.writeValueAsString(ids);}catch(com.fasterxml.jackson.core.JsonProcessingException e){throw invalid();}
    }
    public Result parse(String output,Collection<PeriodicReportToolReader.View> input){
        try{
            if(output==null || output.length()>16384 || input==null || input.isEmpty() || input.size()>3)throw invalid();
            var reports=new LinkedHashMap<Long,PeriodicReportToolReader.View>();for(var v:input){validate(v);if(reports.putIfAbsent(v.reportId(),v)!=null)throw invalid();}
            var root=json.readTree(output);fields(root,Set.of("reports","comparisons"));var rows=root.get("reports");var comparisons=root.get("comparisons");if(!rows.isArray() || rows.size()!=reports.size() || !comparisons.isArray() || comparisons.size()>3)throw invalid();
            var seen=new HashSet<Long>();var text=new StringBuilder("## 知识成长报告解读\n\n模型选择分析重点与建议类型；下列数字和说明由服务端按已核对报告生成。\n\n");
            for(var row:rows){fields(row,Set.of("reportId","revision","observations","suggestions"));long id=id(row.get("reportId"));var v=reports.get(id);if(v==null || !seen.add(id) || id(row.get("revision"))!=v.reportRevision())throw invalid();
                var observations=codes(row.get("observations"),1,9);var suggestions=codes(row.get("suggestions"),0,3);text.append("### ").append(label(v.period())).append(" ").append(v.startDate()).append(" ～ ").append(LocalDate.parse(v.endExclusive()).minusDays(1)).append("\n\n");
                text.append("报告 ").append(id).append(" · 版本 ").append(v.reportRevision()).append(" · 北京时间核对 ").append(Instant.parse(v.verifiedAt()).atZone(ReportPeriod.ZONE).toLocalDateTime()).append(Boolean.TRUE.equals(v.provisional())?" · 当前周期尚未结束\n\n":" · 已结束周期\n\n");
                for(String code:observations){if(!CODES.contains(code))throw invalid();text.append("- ").append(observation(v,code)).append('\n');}
                if(!suggestions.isEmpty())text.append("\n**可选建议（未执行）**\n");for(String code:suggestions){if(!eligible(v,code))throw invalid();text.append("- ").append(ADVICE.get(code)).append('\n');}text.append('\n');
            }
            var pairs=new HashSet<String>();if(!comparisons.isEmpty())text.append("### 跨期记录对照\n\n");
            for(var c:comparisons){fields(c,Set.of("earlierReportId","laterReportId","metric"));long earlier=id(c.get("earlierReportId")),later=id(c.get("laterReportId"));String metric=string(c.get("metric"));var a=reports.get(earlier);var b=reports.get(later);
                if(a==null || b==null || !pairs.add(earlier+":"+later+":"+metric) || !a.period().equals(b.period()) || a.provisional() || b.provisional() || !a.endExclusive().equals(b.startDate()))throw invalid();
                long old=value(a,metric),now=value(b,metric),delta=Math.subtractExact(now,old);String change=old==0?"基期为0，不计算增幅":BigDecimal.valueOf(delta).multiply(BigDecimal.valueOf(100)).divide(BigDecimal.valueOf(old),4,RoundingMode.HALF_UP).stripTrailingZeros().toPlainString()+"%";
                text.append("- ").append(a.startDate()).append("（").append(length(a)).append("天）与 ").append(b.startDate()).append("（").append(length(b)).append("天）的").append(metricLabel(metric)).append("：").append(old).append(" → ").append(now).append("，差值 ").append(delta>0?"+":"").append(delta).append("，相对基期 ").append(change).append("。\n");
            }
            text.append("\n仅统计当前保留记录，不是终身累计。跨期天数可能不同，记录差异不证明学习效率、兴趣变化、能力提升或因果关系。复习与自报实践不等于真实观看时长或客观掌握；未提供的指标不推算。\n");
            if(text.length()>16000)throw invalid();return new Result(VERSION,text.toString(),reports.size(),comparisons.size(),"SERVER_FACT_RENDERING_AND_ARITHMETIC_V1;NO_FREE_FORM_MODEL_CLAIMS");
        }catch(RuntimeException | com.fasterxml.jackson.core.JsonProcessingException e){throw invalid();}
    }
    private static void validate(PeriodicReportToolReader.View v){
        if(v==null || !PeriodicReportToolReader.VERSION.equals(v.version()) || !"CURRENT".equals(v.status()) || !"SUCCEEDED".equals(v.jobState()) || v.reportId()==null || v.reportId()<1 || v.reportRevision()==null || v.reportRevision()<1 || v.data()==null || v.provisional()==null || !"Asia/Shanghai".equals(v.businessZone()) || !"RETAINED_RECORDS_AT_READ_TIME_NOT_LIFETIME_TOTALS".equals(v.scope()) || v.modelInvoked() || v.writesPerformed())throw invalid();
        var a=LocalDate.parse(v.startDate());var z=LocalDate.parse(v.endExclusive());LocalDate expected=switch(v.period()){case "WEEK"->{if(a.getDayOfWeek()!=DayOfWeek.MONDAY)throw invalid();yield a.plusWeeks(1);}case "MONTH"->{if(a.getDayOfMonth()!=1)throw invalid();yield a.plusMonths(1);}case "YEAR"->{if(a.getDayOfYear()!=1)throw invalid();yield a.plusYears(1);}default->throw invalid();};
        var at=Instant.parse(v.verifiedAt());if(!z.equals(expected) || a.isBefore(LocalDate.of(1969,12,29)) || z.getYear()>9999 || at.isBefore(a.atStartOfDay(ReportPeriod.ZONE).toInstant()) || v.provisional()!=at.isBefore(z.atStartOfDay(ReportPeriod.ZONE).toInstant()))throw invalid();
        var c=v.data().counts();var r=c.ratings();long[] counts={c.collectedVideos(),c.savedSegments(),c.submissionRequests(),c.duplicateResourceRequests(),c.reviewEvents(),c.reviewedCards(),c.reviewedVideos(),c.practiceCompletions(),c.practiceReopens(),c.practicedActions(),c.activeLearningDays(),c.longestLearningStreakDays(),r.again(),r.hard(),r.good(),r.easy()};for(long n:counts)if(n<0)throw invalid();
        if(Math.addExact(Math.addExact(r.again(),r.hard()),Math.addExact(r.good(),r.easy()))!=c.reviewEvents() || c.reviewedVideos()>c.reviewedCards() || c.reviewedCards()>c.reviewEvents() || c.practicedActions()>c.practiceCompletions() || c.duplicateResourceRequests()>c.submissionRequests() || c.longestLearningStreakDays()>c.activeLearningDays() || c.activeLearningDays()>0 && c.longestLearningStreakDays()==0 || c.activeLearningDays()>ChronoUnit.DAYS.between(a,Collections.min(List.of(z,at.atZone(ReportPeriod.ZONE).toLocalDate().plusDays(1)))))throw invalid();
        ratio(v.data().collectedReviewCohort(),"PERIOD_COLLECTIONS_WITH_FSRS_REVIEW_IN_SAME_PERIOD_NOT_VIEWS");ratio(v.data().duplicateResourceSubmissions(),"DUPLICATE_RESOURCE_SUBMISSIONS_NOT_SEMANTIC_KNOWLEDGE_DUPLICATION");
        if(v.data().collectedReviewCohort().denominator()!=c.collectedVideos() || v.data().collectedReviewCohort().numerator()>c.reviewedVideos() || v.data().duplicateResourceSubmissions().numerator()!=c.duplicateResourceRequests() || v.data().duplicateResourceSubmissions().denominator()!=c.submissionRequests())throw invalid();
        var keys=new HashSet<String>();for(var u:v.data().unavailable())if(!METRICS.containsKey(u.metric()) || !keys.add(u.metric()))throw invalid();
    }
    private static void ratio(GrowthFactsService.Ratio r,String meaning){if(r==null || r.numerator()<0 || r.denominator()<r.numerator() || !meaning.equals(r.interpretation()))throw invalid();var expected=r.denominator()==0?null:BigDecimal.valueOf(r.numerator()).multiply(BigDecimal.valueOf(100)).divide(BigDecimal.valueOf(r.denominator()),4,RoundingMode.HALF_UP);if(expected==null?r.percent()!=null:r.percent()==null || expected.compareTo(r.percent())!=0)throw invalid();}
    private static String observation(PeriodicReportToolReader.View v,String code){var c=v.data().counts();return switch(code){
        case "COLLECTIONS"->"本周期收藏 "+c.collectedVideos()+" 条视频；收藏不等于已经观看。";
        case "SAVED_SEGMENTS"->"本周期保存知识片段 "+c.savedSegments()+" 条；这不是新增知识掌握量。";
        case "REVIEWS"->"本周期复习评分 "+c.reviewEvents()+" 次，涉及 "+c.reviewedCards()+" 张卡片、"+c.reviewedVideos()+" 条视频；评分次数不是观看时长。";
        case "RATINGS"->"自评记录：忘记了 "+c.ratings().again()+" 次、有点难 "+c.ratings().hard()+" 次、记住了 "+c.ratings().good()+" 次、非常熟练 "+c.ratings().easy()+" 次；这是用户自评，不是客观遗忘率或掌握率。";
        case "PRACTICE"->"自报实践完成 "+c.practiceCompletions()+" 次，涉及 "+c.practicedActions()+" 个任务，重新打开 "+c.practiceReopens()+" 次；不证明已掌握或实际完成质量。";
        case "ACTIVITY"->"记录到学习活动 "+c.activeLearningDays()+" 天，周期内最长连续 "+c.longestLearningStreakDays()+" 天；活动仅含复习评分或自报实践完成。";
        case "COLLECTED_REVIEW_RATIO"->"当期收藏且当期复习过的视频／当期收藏视频："+display(v.data().collectedReviewCohort())+"；不是观看比例，也不是复习任务完成率。";
        case "DUPLICATE_RESOURCE_RATIO"->"相同资源重复提交／提交请求："+display(v.data().duplicateResourceSubmissions())+"；不是语义知识重复率。";
        case "UNAVAILABLE_METRICS"->v.data().unavailable().isEmpty()?"未声明额外缺失指标；不根据计数推断观看或掌握。":"当前未提供："+String.join("、",v.data().unavailable().stream().map(u->METRICS.get(u.metric())).toList())+"；缺少记录时不推算。";
        default->throw invalid();};}
    private static String display(GrowthFactsService.Ratio r){return r.numerator()+"/"+r.denominator()+"（"+(r.percent()==null?"分母为0，不计算比例":r.percent().stripTrailingZeros().toPlainString()+"%")+"）";}
    private static boolean eligible(PeriodicReportToolReader.View v,String code){var c=v.data().counts();return switch(code){case "RECALL_SAVED"->c.collectedVideos()>0 || c.reviewedCards()>0;case "PRACTICE_ONE"->c.savedSegments()>0;case "CHECK_DUPLICATES"->c.duplicateResourceRequests()>0;case "REVISIT_AGAIN"->c.ratings().again()>0;case "SAVE_KEY_SEGMENTS"->c.collectedVideos()>0 && c.savedSegments()==0;case "START_COLLECTION"->c.collectedVideos()==0;case "REVIEW_PRACTICE_RESULT"->c.practiceCompletions()>0;default->false;};}
    private static long value(PeriodicReportToolReader.View v,String m){var c=v.data().counts();return switch(m){case "COLLECTIONS"->c.collectedVideos();case "SAVED_SEGMENTS"->c.savedSegments();case "REVIEW_EVENTS"->c.reviewEvents();case "REVIEWED_CARDS"->c.reviewedCards();case "PRACTICE_COMPLETIONS"->c.practiceCompletions();case "ACTIVE_DAYS"->c.activeLearningDays();default->throw invalid();};}
    private static String metricLabel(String m){return switch(m){case "COLLECTIONS"->"收藏视频数";case "SAVED_SEGMENTS"->"保存片段数";case "REVIEW_EVENTS"->"复习评分次数";case "REVIEWED_CARDS"->"复习卡片数";case "PRACTICE_COMPLETIONS"->"自报实践完成次数";case "ACTIVE_DAYS"->"学习活动天数";default->throw invalid();};}
    private static long length(PeriodicReportToolReader.View v){return ChronoUnit.DAYS.between(LocalDate.parse(v.startDate()),LocalDate.parse(v.endExclusive()));}
    private static String label(String kind){return switch(kind){case "WEEK"->"周报";case "MONTH"->"月报";case "YEAR"->"年报";default->throw invalid();};}
    private static List<String> codes(JsonNode n,int min,int max){if(n==null || !n.isArray() || n.size()<min || n.size()>max)throw invalid();var r=new ArrayList<String>();for(var s:n){String v=string(s);if(r.contains(v))throw invalid();r.add(v);}return r;}
    private static String string(JsonNode n){if(n==null || !n.isTextual())throw invalid();return n.textValue();}
    private static long id(JsonNode n){if(n==null || !n.isIntegralNumber() || !n.canConvertToLong() || n.longValue()<1)throw invalid();return n.longValue();}
    private static void fields(JsonNode n,Set<String> expected){if(n==null || !n.isObject())throw invalid();var keys=new HashSet<String>();n.fieldNames().forEachRemaining(keys::add);if(!keys.equals(expected))throw invalid();}
    private static IllegalArgumentException invalid(){return new IllegalArgumentException("Invalid structured report interpretation");}
}
