package com.fragpicker.review;

import com.fragpicker.usage.UsageAdmissionFailure;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;

/** One bounded queue execution. No scheduling or public submission is enabled by this component. */
@Service
@Profile("database")
public class ReviewGenerationExecutor {
    private final ReviewGenerationQueue queue;
    private final ReviewUsageGateway gateway;
    public ReviewGenerationExecutor(ReviewGenerationQueue queue,ReviewUsageGateway gateway){this.queue=queue;this.gateway=gateway;}
    public boolean runOnce(){
        var candidate=queue.claim();if(candidate.isEmpty())return false;
        var lease=candidate.get();
        try{
            var job=queue.get(lease.owner(),lease.id());
            gateway.generate(lease,job.pricingHash());
            queue.complete(lease);
        }catch(UsageAdmissionFailure e){queue.failed(lease,e.code(),e.retryAt());}
        catch(RuntimeException e){queue.failed(lease,null,null);}
        return true;
    }
}
