package com.fragpicker.sync;

import com.fragpicker.review.ReviewScheduleService;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** One independent event transaction; instance check and shared FSRS write use the same database transaction. */
@Service @Profile("database")
public class OfflineReviewWriter {
    private final SyncIdentityService identity;private final ReviewScheduleService reviews;
    public OfflineReviewWriter(SyncIdentityService identity,ReviewScheduleService reviews){this.identity=identity;this.reviews=reviews;}
    @Transactional
    public ReviewScheduleService.Accepted submit(long owner,OfflineReviewProtocol.Entry entry,String expectedInstance){
        identity.requireForWrite(expectedInstance);
        return reviews.submit(owner,entry.cardId(),new ReviewScheduleService.Submit(entry.eventId(),entry.cardRevision(),entry.rating(),entry.reviewedAt()));
    }
}
