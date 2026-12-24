package com.fragpicker.chat.turn;

import com.fragpicker.knowledge.search.SearchResponse;
import java.util.List;

public record ChatTurnResult(String answer, List<SearchResponse.Hit> cards, boolean contextTruncated, int modelRounds, int toolCalls,
    @com.fasterxml.jackson.annotation.JsonIgnore com.fragpicker.review.chat.ReviewQuestions.Payload reviewQuestions) {
    public ChatTurnResult { cards = List.copyOf(cards); }
    public ChatTurnResult(String answer,List<SearchResponse.Hit> cards,boolean contextTruncated,int modelRounds,int toolCalls){this(answer,cards,contextTruncated,modelRounds,toolCalls,null);}
    @Override public String toString() { return "ChatTurnResult[content=REDACTED]"; }
}
