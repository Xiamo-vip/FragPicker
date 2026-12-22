package com.fragpicker.knowledge.claim.compare;

import com.fragpicker.usage.*;
import org.slf4j.*;
import org.springframework.scheduling.annotation.Scheduled;

public class ComparisonWorker {
    private static final Logger log=LoggerFactory.getLogger(ComparisonWorker.class);
    private final ComparisonJobStore store;private final UsageGateway usage;private final ComparisonJobMapper jobs;private final ClaimPairComparer comparer;
    public ComparisonWorker(ComparisonJobStore store,UsageGateway usage,ComparisonJobMapper jobs,ClaimPairComparer comparer){this.store=store;this.usage=usage;this.jobs=jobs;this.comparer=comparer;}
    @Scheduled(fixedDelayString="${fragpicker.knowledge.claims.manual.poll-delay}",initialDelayString="${fragpicker.knowledge.claims.manual.poll-delay}")
    public void poll(){try{runOnce();}catch(Exception failure){log.warn("Comparison poll deferred ({})",failure.getClass().getSimpleName());}}
    public boolean runOnce(){
        var next=store.claim();if(next.isEmpty())return false;var claimed=next.get();var lease=claimed.lease();
        if(claimed.interrupted()){var row=jobs.get(lease.userId(),lease.id());if(row!=null)usage.interruptedComparison(row.userId(),row.usageId());return true;}
        var row=store.prepare(lease);if(row==null)return true;
        if(!row.callState().equals("RESPONSE_SAVED")){
            try{usage.compare(lease,row.pricingHash(),comparer.request(store.input(row.inputJson())),response->store.response(lease,response==null || response.aiMessage()==null?null:response.aiMessage().text()));}
            catch(UsageAdmissionFailure denied){store.budgetWait(lease,denied);return true;}
            catch(RuntimeException failure){store.failedCall(lease);return true;}
        }
        try{store.publish(lease,comparer);}catch(IllegalArgumentException invalid){store.invalidResponse(lease);}catch(RuntimeException failure){store.localFailure(lease);}
        return true;
    }
}
