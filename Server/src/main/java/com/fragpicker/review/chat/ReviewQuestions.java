package com.fragpicker.review.chat;

import com.fragpicker.review.*;
import java.util.List;

/** Owned evidence is server-bound; only View is sent to the model. Payload is internal durable chat data. */
public final class ReviewQuestions {
    private ReviewQuestions(){}
    public static final String VERSION="CHAT_REVIEW_QUESTIONS_V1";
    public record Request(Long segmentId,Long fragmentId,Long startMs,Long endMs,Long maxQuestions,List<String> kinds){}
    public record Context(long owner,Long segmentId,Long segmentRevision,long fragmentId,long startMs,long endMs,
        int maxQuestions,List<String> kinds,List<ReviewDraftSourceMapper.Source> sources,String fingerprint,String version,String draftVersion) {
        public Context { kinds=List.copyOf(kinds);sources=List.copyOf(sources); }
        public Context(long owner,Long segmentId,Long segmentRevision,long fragmentId,long startMs,long endMs,int maxQuestions,
            List<String> kinds,List<ReviewDraftSourceMapper.Source> sources,String fingerprint,String version){
            this(owner,segmentId,segmentRevision,fragmentId,startMs,endMs,maxQuestions,kinds,sources,fingerprint,version,ReviewDrafts.VERSION);
        }
        @Override public String toString(){return "ChatReviewContext[REDACTED]";}
    }
    public record View(String version,Long segmentId,long fragmentId,long startMs,long endMs,int maxQuestions,List<String> kinds,
        List<ReviewDraftSourceMapper.Source> sources,String evidenceScope,boolean notExhaustive,boolean reviewRequired,
        boolean confirmationRequired,String semanticSupport,boolean modelInvoked,boolean cardWritesPerformed) {
        public View { kinds=List.copyOf(kinds);sources=List.copyOf(sources); }
        @Override public String toString(){return "ChatReviewToolView[REDACTED]";}
    }
    public record Observation(Context context,View view) {
        @Override public String toString(){return "ChatReviewObservation[REDACTED]";}
    }
    public record Payload(Context context,String responseJson) {
        @Override public String toString(){return "ChatReviewPayload[REDACTED]";}
    }
}
