package com.fragpicker.review;

import com.fragpicker.usage.UsageLedgerService;
import com.fragpicker.user.UserAccountMapper;
import java.util.Objects;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;

@Service
@Profile("database")
public class FeynmanGenerationResponseStore {
    private final UserAccountMapper users;private final FeynmanGenerationMapper jobs;private final UsageLedgerService usage;
    public FeynmanGenerationResponseStore(UserAccountMapper users,FeynmanGenerationMapper jobs,UsageLedgerService usage){this.users=users;this.jobs=jobs;this.usage=usage;}
    @Transactional(propagation=Propagation.REQUIRES_NEW)
    public void save(FeynmanGenerationQueue.Lease lease,String text){
        if(text==null || text.length()>32768)throw new IllegalArgumentException("Invalid Feynman response");
        var user=users.lockById(lease.owner());var row=jobs.lock(lease.owner(),lease.id());
        if(user==null || !Boolean.TRUE.equals(user.getEnabled()) || row==null || !row.state().equals("RUNNING") || !Objects.equals(row.leaseToken(),lease.token()) || row.usageId()==null)throw new IllegalStateException("Feynman response lease lost");
        if(row.callState().equals("RESPONSE_SAVED") && text.equals(row.responseText()))return;
        // A late response may checkpoint the same unreplaced STARTED lease; cancellation/recovery wins its lock.
        if(jobs.response(lease,text)!=1)throw new IllegalStateException("Feynman response checkpoint lost");
    }
    /** Each settlement commits independently; no queue/user lock is held across this loop. No provider I/O. */
    public int reconcileInterrupted(){
        int count=0;for(var entry:jobs.interruptedUsage()){
            usage.finishFeynman(entry.userId(),entry.id(),null,null,0,"FEYNMAN_CALL_INTERRUPTED");count++;
        }
        return count;
    }
}
