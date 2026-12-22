package com.fragpicker.review;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.openspacedrepetition.*;
import java.time.Instant;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

/** Pinned upstream implementation, default weights, deterministic replay; never estimates actual mastery. */
@Component
@Profile("database")
public class FsrsEngine {
    public static final String VERSION="JAVA_FSRS_1.0.0_DEFAULT_V1";
    private final ObjectMapper json=new ObjectMapper();
    public record Value(String state,Integer step,Double stability,Double difficulty,Instant dueAt,Instant lastReviewAt,String cardJson){}
    private Scheduler scheduler(){return Scheduler.builder().enableFuzzing(false).build();}
    public String configuration(){return scheduler().toJson();}
    public boolean supports(String version,String configuration){
        if(!VERSION.equals(version))return false;
        try{return json.readTree(configuration()).equals(json.readTree(configuration));}
        catch(JsonProcessingException | IllegalArgumentException e){return false;}
    }
    public Value initial(Instant created){
        // Upstream cardId is int; it is not the application's 64-bit database identifier.
        return value(Card.builder().cardId(0).due(created).build());
    }
    public Value decode(String stored){return value(Card.fromJson(stored));}
    public Value review(Value previous,String rating,Instant at){
        var card=Card.fromJson(previous.cardJson());
        if(card.getLastReview()!=null && at.isBefore(card.getLastReview()))throw new IllegalArgumentException("Review order must be chronological");
        var next=scheduler().reviewCard(card,Rating.valueOf(rating),at).card();
        if(next.getStability()==null || !Double.isFinite(next.getStability()) || next.getStability()<=0
            || next.getDifficulty()==null || !Double.isFinite(next.getDifficulty()) || next.getDifficulty()<1 || next.getDifficulty()>10
            || !at.equals(next.getLastReview()) || !next.getDue().isAfter(at))throw new IllegalStateException("Invalid FSRS result");
        return value(next);
    }
    private Value value(Card card){return new Value(card.getState().name(),card.getStep(),card.getStability(),card.getDifficulty(),card.getDue(),card.getLastReview(),card.toJson());}
}
