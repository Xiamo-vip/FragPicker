package com.fragpicker.learning.action;

import com.fragpicker.integration.chat.ChatModelProperties;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;

class ActionAiSettingsTest {
    @Test void defaultsDoNotEnableGeneration(){var s=new ActionAiSettings(false,null);assertThat(s.enabled()).isFalse();assertThat(s.pollDelay()).isEqualTo(Duration.ofSeconds(10));}
    @Test void pollingIsBounded(){
        assertThat(new ActionAiSettings(true,Duration.ofSeconds(1)).pollDelay()).isEqualTo(Duration.ofSeconds(1));
        assertThat(new ActionAiSettings(true,Duration.ofHours(1)).pollDelay()).isEqualTo(Duration.ofHours(1));
        for(var d:new Duration[]{Duration.ZERO,Duration.ofMillis(999),Duration.ofSeconds(-1),Duration.ofHours(1).plusNanos(1)})assertThatThrownBy(()->new ActionAiSettings(true,d)).isInstanceOf(IllegalArgumentException.class);
    }
    @Test void enabledWorkerRequiresExplicitValidExistingProvider(){
        var s=new ActionAiSettings(true,null);
        assertThatThrownBy(()->new ActionAiWorker(null,null,new ChatModelProperties(false,null,null,null,null,null),s)).hasMessageContaining("ACTION_AI_ENABLED requires AI_CHAT_ENABLED=true");
        assertThatThrownBy(()->new ActionAiWorker(null,null,new ChatModelProperties(true,"http://127.0.0.1:1/v1",null,"fixture",Duration.ofSeconds(1),256),s)).hasMessageContaining("AI_CHAT_API_KEY");
        assertThatCode(()->new ActionAiWorker(null,null,new ChatModelProperties(true,"http://127.0.0.1:1/v1","fixture-only-key","fixture",Duration.ofSeconds(1),256),s)).doesNotThrowAnyException();
    }
}
