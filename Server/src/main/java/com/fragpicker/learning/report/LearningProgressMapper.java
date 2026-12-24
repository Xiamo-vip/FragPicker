package com.fragpicker.learning.report;

import java.time.LocalDateTime;
import org.apache.ibatis.annotations.*;

/** One aggregate, no question/answer/media payloads and no writes. Current revision matches the review queue. */
@Mapper
public interface LearningProgressMapper {
    record Queue(long activeCards,long dueNow,long ungradedCurrentRevision,long scheduledDueNow,long scheduledLater) {
        public Queue {
            if(activeCards<0 || dueNow<0 || ungradedCurrentRevision<0 || scheduledDueNow<0 || scheduledLater<0
                || activeCards!=Math.addExact(Math.addExact(ungradedCurrentRevision,scheduledDueNow),scheduledLater)
                || dueNow!=Math.addExact(ungradedCurrentRevision,scheduledDueNow))throw new IllegalArgumentException("Invalid review queue counts");
        }
    }
    @Select("""
        SELECT COUNT(*) active_cards,
          COALESCE(SUM(COALESCE(s.due_at,c.updated_at)<=#{asOf}),0) due_now,
          COALESCE(SUM(s.card_id IS NULL),0) ungraded_current_revision,
          COALESCE(SUM(s.card_id IS NOT NULL AND s.due_at<=#{asOf}),0) scheduled_due_now,
          COALESCE(SUM(s.card_id IS NOT NULL AND s.due_at>#{asOf}),0) scheduled_later
        FROM review_cards c JOIN fragments f ON f.id=c.fragment_id AND f.user_id=c.user_id
        LEFT JOIN review_states s ON s.card_id=c.id AND s.user_id=c.user_id AND s.card_revision=c.revision
        WHERE c.user_id=#{owner} AND c.deleted=FALSE AND c.updated_at<=#{asOf}
        """)
    @Options(timeout=5)
    Queue queue(@Param("owner")long owner,@Param("asOf")LocalDateTime asOf);
}
