package com.fragpicker.knowledge.backfill;

import com.fragpicker.ingestion.VisualJobStore;
import com.fragpicker.knowledge.index.IndexStore;
import java.time.LocalDateTime;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class VisualIndexRefreshConfigurationTest {
    @Test void onlySchedulesRefreshWhenBothIndexingAndTheLocalRefreshFlagAreEnabled(){
        for(boolean index:new boolean[]{false,true})for(boolean refresh:new boolean[]{false,true}){
            new ApplicationContextRunner().withUserConfiguration(VisualIndexRefreshEvents.class,VisualIndexRefreshWorker.class)
                .withPropertyValues("spring.profiles.active=database","fragpicker.knowledge.index.enabled="+index,
                    "fragpicker.knowledge.index.refresh-visual-enabled="+refresh)
                .withBean(VisualIndexRefreshMapper.class,()->mock(VisualIndexRefreshMapper.class))
                .withBean(VisualIndexRefreshService.class,()->mock(VisualIndexRefreshService.class))
                .run(ctx->{assertThat(ctx).hasNotFailed();
                    if(refresh)assertThat(ctx).hasSingleBean(VisualIndexRefreshEvents.class);else assertThat(ctx).doesNotHaveBean(VisualIndexRefreshEvents.class);
                    if(index&&refresh)assertThat(ctx).hasSingleBean(VisualIndexRefreshWorker.class);else assertThat(ctx).doesNotHaveBean(VisualIndexRefreshWorker.class);
                });
        }
    }
    @Test void eventsCarryTheCommittedVisualGenerationAndDoNotPerformInference(){
        var data=mock(VisualIndexRefreshMapper.class);var epoch=LocalDateTime.of(2026,1,1,0,0);
        when(data.visual(7,9)).thenReturn(new VisualIndexRefreshMapper.Visual("a".repeat(64),epoch));
        var events=new VisualIndexRefreshEvents(data);events.visual(new VisualJobStore.Completed(7,9));
        events.indexed(new IndexStore.Published(7,9));
        verify(data).dirty(7,9,epoch);verify(data).dirty(7,9,null);
    }
}
