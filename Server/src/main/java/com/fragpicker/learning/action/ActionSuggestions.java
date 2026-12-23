package com.fragpicker.learning.action;

import com.fragpicker.review.ReviewDraftSourceMapper.Source;
import java.util.*;
import java.util.regex.*;

/** Bounded literal-operation baseline, not an LLM or semantic entailment judgement. Never executes text. */
public final class ActionSuggestions {
    public static final String VERSION="ACTION_LOCAL_RULES_V1";
    private static final String ZH="打开|创建|新建|配置|设置|安装|运行|编写|实现|练习|完成|修改|输入|点击|选择|保存|导出|导入|复制|粘贴|调整|添加|删除|启动|关闭|测试|验证|执行|尝试|测量|记录|计算|对比|搭建|部署|使用";
    private static final String EN="open|create|configure|install|run|write|implement|practice|complete|click|select|save|export|import|add|delete|test|verify|execute|try|measure|record|compare|deploy";
    private static final int FLAGS=Pattern.CASE_INSENSITIVE|Pattern.UNICODE_CASE;
    private static final Pattern STEP=Pattern.compile("^(?:(?:[-*•·▶→✅]\\s*)|(?:(?:第\\s*[一二三四五六七八九十0-9]+\\s*步|步骤\\s*[0-9]+|step\\s+[0-9]+|[0-9]+[.、)])\\s*[:：、.)]?\\s*)|(?:(?:首先|然后|接着|最后|先|再|请先|请|建议你|建议|please|first|then|next|finally)\\s*[:：,，]?\\s*))",FLAGS);
    private static final Pattern CONDITION=Pattern.compile("^(?:(?:如果|当|仅当|只有|针对|对于|在)[^，,:：。！？!?;；\\n]{1,100}[，,:：]\\s*|(?:if|when|in|on|for)\\b[^,;.!?\\n]{1,100},\\s*)",FLAGS);
    private static final Pattern CONTEXT=Pattern.compile("^在[^，。！？!?;；\\n]{1,60}?(?=(?:"+ZH+"))",FLAGS);
    private static final Pattern VERB=Pattern.compile("^(?:(?:"+ZH+")|(?:"+EN+")\\b\\s+)",FLAGS);
    private static final Pattern NEGATIVE=Pattern.compile("不要|请勿|切勿|无需|不必|禁止|不建议|不应|不能|避免|勿|\\bnever\\b|\\bdo\\s+not\\b|\\bdon't\\b|\\bavoid\\b|\\bmust\\s+not\\b",FLAGS);
    private static final Pattern UNCERTAIN=Pattern.compile("可能|或许|也许|不确定|据说|\\bperhaps\\b|\\bmaybe\\b",FLAGS);
    private static final Pattern DEFINITION=Pattern.compile("可以|能够|能让|用于|意味着|定义为|就是|有助于|是[^，,。]{0,30}(?:方法|方式|过程|概念)|\\b(?:can|means|allows|is defined)\\b",FLAGS);
    public record Evidence(int sourceIndex,int startUtf16,int endUtf16,String quote,String sourceKind,long sourceOrdinal,
        long startMs,long endMs,String sourceHash,String timePrecision,boolean contextExtendsSegment){
        @Override public String toString(){return "ActionSuggestionEvidence[REDACTED]";}
    }
    public record Candidate(int index,String title,String description,List<String> conditions,Evidence evidence,
        boolean requiresTitleEdit,String origin,String semanticSupport,boolean reviewRequired,String candidateFingerprint){
        public Candidate{conditions=List.copyOf(conditions);}
        public Candidate fingerprint(String value){return new Candidate(index,title,description,conditions,evidence,requiresTitleEdit,origin,semanticSupport,reviewRequired,value);}
        @Override public String toString(){return "LocalActionCandidate[index="+index+"]";}
    }
    public record Batch(String algorithmVersion,String mode,String status,ActionSourceService.Preview source,List<Candidate> items,
        int matchedCandidates,int duplicateQuotesExcluded,int excludedWindows,boolean hasMore,boolean notExhaustive,
        boolean persisted,boolean confirmationRequired,String conditionsInterpretation){
        public Batch{items=List.copyOf(items);}
        public Batch items(List<Candidate> value){return new Batch(algorithmVersion,mode,status,source,value,matchedCandidates,duplicateQuotesExcluded,excludedWindows,hasMore,notExhaustive,persisted,confirmationRequired,conditionsInterpretation);}
        @Override public String toString(){return "LocalActionBatch[status="+status+"]";}
    }
    public Batch extract(ActionSourceService.Preview input){
        if(input==null || !ActionSourceService.VERSION.equals(input.version()) || input.sources().size()>6)throw new IllegalArgumentException("Invalid action evidence window");
        var found=new ArrayList<Candidate>();var seen=new HashSet<String>();int duplicates=0,excluded=0;
        for(int n=0;n<input.sources().size();n++){
            Source source=input.sources().get(n);validate(source);
            // Do not drop a negation's preceding sentence and turn its following example into an instruction.
            if(NEGATIVE.matcher(source.text()).find()){excluded++;continue;}
            int begin=0;
            for(int i=0;i<=source.text().length();i++){
                boolean end=i==source.text().length();char c=end?0:source.text().charAt(i);
                boolean stop=end || "。！？!?；;\n\r".indexOf(c)>=0 || c=='.' && (i+1==source.text().length() || Character.isWhitespace(source.text().charAt(i+1)));
                if(!stop)continue;
                int finish=end?i:(c=='\n' || c=='\r'?i:i+1);int start=begin;begin=i+1;
                while(start<finish && Character.isWhitespace(source.text().codePointAt(start)))start+=Character.charCount(source.text().codePointAt(start));
                while(finish>start && Character.isWhitespace(source.text().codePointBefore(finish)))finish-=Character.charCount(source.text().codePointBefore(finish));
                if(start==finish)continue;String quote=source.text().substring(start,finish);
                if(quote.indexOf('?')>=0 || quote.indexOf('？')>=0 || UNCERTAIN.matcher(quote).find())continue;
                String action=stripSteps(trimEnd(quote));var conditions=new ArrayList<String>();var condition=CONDITION.matcher(action);
                if(condition.find()){conditions.add(condition.group().replaceFirst("[，,:：]\\s*$","").strip());action=action.substring(condition.end()).strip();}
                else{var context=CONTEXT.matcher(action);if(context.find()){conditions.add(context.group().strip());action=action.substring(context.end()).strip();}}
                action=stripSteps(action);var verb=VERB.matcher(action);
                if(!verb.find() || !ActionRules.meaningful(action.substring(verb.end())) || action.substring(verb.end()).strip().codePointCount(0,action.substring(verb.end()).strip().length())<2 || DEFINITION.matcher(action).find())continue;
                if(!seen.add(quote)){duplicates++;continue;}
                boolean truncated=action.codePointCount(0,action.length())>200;String title=(truncated?action.substring(0,action.offsetByCodePoints(0,180))+"…":action).replace('\t',' ');
                var evidence=new Evidence(n,start,finish,quote,source.sourceKind(),source.sourceOrdinal(),source.startMs(),source.endMs(),source.sourceHash(),"SOURCE_SENTENCE_OR_FRAME_NOT_WORD_ALIGNMENT",source.startMs()<input.startMs() || source.endMs()>input.endMs());
                found.add(new Candidate(found.size(),title,"原文操作候选：\n"+quote+"\n\n请核对适用条件后在自己的环境实践，并记录结果。",conditions,evidence,truncated,"LOCAL_RULE_CANDIDATE","NOT_ASSESSED",true,null));
            }
        }
        String status=input.sources().isEmpty()?"INSUFFICIENT_EVIDENCE":found.isEmpty()?"NO_EXPLICIT_ACTION_FOUND":"DRAFT_ONLY";
        return new Batch(VERSION,"LOCAL_LITERAL_RULES_NO_MODEL",status,input,found.stream().limit(5).toList(),found.size(),duplicates,excluded,found.size()>5,true,false,true,"EXPLICIT_PREFIX_ONLY_MAY_BE_INCOMPLETE");
    }
    private String stripSteps(String value){for(int i=0;i<4;i++){var m=STEP.matcher(value);if(!m.find())break;value=value.substring(m.end()).strip();}return value;}
    private String trimEnd(String value){int end=value.length();while(end>0 && "。！？!?；;.".indexOf(value.charAt(end-1))>=0)end--;return value.substring(0,end).strip();}
    private void validate(Source s){
        if(s==null || !Set.of("TRANSCRIPT","OCR").contains(s.sourceKind()) || s.sourceOrdinal()<0 || s.startMs()<0 || s.endMs()<s.startMs() || s.sourceKind().equals("OCR") && (s.startMs()!=s.endMs() || s.sourceOrdinal()!=s.startMs()))throw new IllegalArgumentException("Invalid action evidence window");
        try{ActionRules.fingerprint(s.sourceHash());ActionRules.text(s.text(),500,false);if(!ActionRules.meaningful(s.text()))throw ActionRules.invalid();}catch(RuntimeException e){throw new IllegalArgumentException("Invalid action evidence window");}
    }
}
