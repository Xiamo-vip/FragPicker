package com.fragpicker.review;

import com.fragpicker.user.UserAccountMapper;
import java.util.Objects;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;

@Service
@Profile("database")
public class ReviewGenerationResponseStore {
    private final UserAccountMapper users;private final ReviewGenerationMapper jobs;
    public ReviewGenerationResponseStore(UserAccountMapper users,ReviewGenerationMapper jobs){this.users=users;this.jobs=jobs;}
    @Transactional(propagation=Propagation.REQUIRES_NEW)
    public void save(ReviewGenerationQueue.Lease lease,String text){
        if(text==null || text.length()>32768)throw new IllegalArgumentException("Invalid review response");
        var user=users.lockById(lease.owner());var row=jobs.lock(lease.owner(),lease.id());
        if(user==null || !Boolean.TRUE.equals(user.getEnabled()) || row==null || !row.state().equals("RUNNING") || !Objects.equals(row.leaseToken(),lease.token()))throw new IllegalStateException("Review response lease lost");
        if(row.callState().equals("RESPONSE_SAVED") && text.equals(row.responseText()))return;
        if(jobs.response(lease,text)!=1)throw new IllegalStateException("Review response checkpoint lost");
    }
}
