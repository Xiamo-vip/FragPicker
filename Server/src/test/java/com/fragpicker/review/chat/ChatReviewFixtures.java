package com.fragpicker.review.chat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fragpicker.review.*;
import java.util.*;

public final class ChatReviewFixtures {
    private ChatReviewFixtures(){}
    public static final ObjectMapper JSON=new ObjectMapper().findAndRegisterModules();
    public static final String TEXT="导数表示变化率。代码：x = 1";
    public static ReviewDraftSourceMapper.Source source(){return new ReviewDraftSourceMapper.Source("TRANSCRIPT",0,0,5000,TEXT,"a".repeat(64),false);}
    public static ReviewQuestions.Context context(){return new ReviewQuestions.Context(9,null,null,42,0,5000,3,
        Arrays.stream(ReviewDrafts.Kind.values()).map(Enum::name).toList(),List.of(source()),"a".repeat(64),ReviewQuestions.VERSION);}
    public static ReviewQuestions.Observation observation(ReviewQuestions.Context c){return new ReviewQuestions.Observation(c,
        new ReviewQuestions.View(c.version(),c.segmentId(),c.fragmentId(),c.startMs(),c.endMs(),c.maxQuestions(),c.kinds(),c.sources(),ReviewDraftPreviewService.SCOPE,true,true,true,"NOT_ASSESSED",false,false));}
    public static String response(){return """
        {"items":[{"kind":"QUESTION_ANSWER","question":"导数表示什么？","answer":"变化率","options":[],"correctIndex":null,"code":null,"sourceIndex":0,"quote":"导数表示变化率。"}]}
        """.strip();}
    public static ReviewDrafts.Batch batch(){return new ReviewDrafts(JSON).parse(response(),List.of(source().sample()));}
}
