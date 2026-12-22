package com.fragpicker.review;

import java.time.*;
import java.time.temporal.ChronoUnit;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;

class FsrsEngineTest {
    final FsrsEngine engine=new FsrsEngine();
    final Instant start=Instant.parse("2022-11-29T12:30:00Z");
    // Reference cases from java-fsrs v1.0.0 FSRSTest, MIT; full upstream license is packaged.
    @Test void pinnedUpstreamIntervalReferenceSequence(){
        var card=engine.initial(start);var at=start;var days=new ArrayList<Long>();
        for(String rating:List.of("GOOD","GOOD","GOOD","GOOD","GOOD","GOOD","AGAIN","AGAIN","GOOD","GOOD","GOOD","GOOD","GOOD")){
            card=engine.review(card,rating,at);days.add(ChronoUnit.DAYS.between(at,card.dueAt()));at=card.dueAt();
        }
        assertThat(days).containsExactly(0L,4L,14L,45L,135L,372L,0L,0L,2L,5L,10L,20L,40L);
    }
    @Test void pinnedUpstreamMemoryReferenceValues(){
        var card=engine.initial(start);var at=start;
        var ratings=List.of("AGAIN","GOOD","GOOD","GOOD","GOOD","GOOD");int[] days={0,0,1,3,8,21};
        for(int i=0;i<days.length;i++){at=at.plus(days[i],ChronoUnit.DAYS);card=engine.review(card,ratings.get(i),at);}
        card=engine.review(card,"GOOD",at);
        assertThat(card.stability()).isCloseTo(49.4472,within(0.0001));assertThat(card.difficulty()).isCloseTo(6.8271,within(0.0001));
    }
    @Test void allFourRatingsUseRealUpstreamDefaultWeightsAndSteps(){
        var delays=new ArrayList<Duration>();
        for(String rating:List.of("AGAIN","HARD","GOOD","EASY"))delays.add(Duration.between(start,engine.review(engine.initial(start),rating,start).dueAt()));
        assertThat(delays).containsExactly(Duration.ofMinutes(1),Duration.ofSeconds(330),Duration.ofMinutes(10),Duration.ofDays(16));
    }
    @Test void storedRoundTripAndNewEngineRemainDeterministic(){
        var first=engine.review(engine.initial(start),"EASY",start);var second=new FsrsEngine().decode(first.cardJson());
        assertThat(engine.review(first,"AGAIN",start.plus(2,ChronoUnit.DAYS))).isEqualTo(engine.review(second,"AGAIN",start.plus(2,ChronoUnit.DAYS)));
        assertThat(engine.review(first,"AGAIN",start.plus(2,ChronoUnit.DAYS)).state()).isEqualTo("RELEARNING");
    }
    @Test void rejectsReverseTimeAndUnsupportedVersionsOrChangedParameters(){
        var first=engine.review(engine.initial(start),"GOOD",start);
        assertThatThrownBy(()->engine.review(first,"GOOD",start.minusSeconds(1))).isInstanceOf(IllegalArgumentException.class);
        assertThat(engine.supports(FsrsEngine.VERSION,engine.configuration())).isTrue();
        assertThat(engine.supports("other",engine.configuration())).isFalse();
        assertThat(engine.supports(FsrsEngine.VERSION,engine.configuration().replace("0.9","0.8"))).isFalse();
        assertThat(engine.supports(FsrsEngine.VERSION,"not-json")).isFalse();
    }
    @Test void applicationIdsAreNotNarrowedIntoUpstreamIntIdentity(){
        assertThat(engine.initial(start).cardJson()).contains("\"cardId\":0");
        assertThat(engine.initial(start).lastReviewAt()).isNull();assertThat(engine.initial(start).stability()).isNull();
    }
}
