package com.fragpicker.knowledge.backfill;

import com.fragpicker.ingestion.VisualJobStore.Completed;
import com.fragpicker.knowledge.index.IndexStore.Published;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.*;

@Component
@Profile("database")
@ConditionalOnProperty(prefix="fragpicker.knowledge.index",name="refresh-visual-enabled",havingValue="true",matchIfMissing=true)
public class VisualIndexRefreshEvents {
    private final VisualIndexRefreshMapper data;
    public VisualIndexRefreshEvents(VisualIndexRefreshMapper data){this.data=data;}
    @TransactionalEventListener(phase=TransactionPhase.BEFORE_COMMIT)
    public void visual(Completed event){
        var visual=data.visual(event.owner(),event.fragmentId());
        data.dirty(event.owner(),event.fragmentId(),visual==null?null:visual.updatedAt());
    }
    @TransactionalEventListener(phase=TransactionPhase.BEFORE_COMMIT)
    public void indexed(Published event){data.dirty(event.owner(),event.fragmentId(),null);}
}
