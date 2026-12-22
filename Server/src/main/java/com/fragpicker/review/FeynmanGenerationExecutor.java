package com.fragpicker.review;

import com.fragpicker.usage.UsageAdmissionFailure;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;

/** One bounded execution. Provider I/O never occurs inside queue transactions. */
@Service
@Profile("database")
public class FeynmanGenerationExecutor {
    private final FeynmanGenerationQueue queue;private final FeynmanUsageGateway gateway;private final FeynmanGenerationMapper jobs;
    public FeynmanGenerationExecutor(FeynmanGenerationQueue queue,FeynmanUsageGateway gateway,FeynmanGenerationMapper jobs){this.queue=queue;this.gateway=gateway;this.jobs=jobs;}
    public boolean runOnce(){
        var candidate=queue.claim();if(candidate.isEmpty())return false;var lease=candidate.get();
        try{var job=queue.get(lease.owner(),lease.id());gateway.generate(lease,job.pricingHash());queue.complete(lease);}
        catch(UsageAdmissionFailure e){queue.failed(lease,e.code(),e.retryAt());}
        catch(RuntimeException e){
            var row=jobs.get(lease.owner(),lease.id());
            // A valid durable response survives settlement failure. Retry only local validation, never the SDK.
            // If local persistence still fails, let the lease expire for checkpoint recovery on a later tick.
            if(row!=null && row.callState().equals("RESPONSE_SAVED"))queue.complete(lease);
            else queue.failed(lease,null,null);
        }
        return true;
    }
}
