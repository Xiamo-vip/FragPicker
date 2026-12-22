package com.fragpicker.review;

import java.time.Duration;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;

class ReviewGenerationSettingsTest {
    @Test void defaultsAreOffAndPollingIsBounded(){
        var defaults=new ReviewGenerationSettings(false,null);
        assertThat(defaults.enabled()).isFalse();assertThat(defaults.pollDelay()).isEqualTo(Duration.ofSeconds(10));
        assertThatThrownBy(()->new ReviewGenerationSettings(true,Duration.ZERO)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(()->new ReviewGenerationSettings(true,Duration.ofMillis(999))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(()->new ReviewGenerationSettings(true,Duration.ofHours(2))).isInstanceOf(IllegalArgumentException.class);
        assertThat(new ReviewGenerationSettings(true,Duration.ofHours(1)).enabled()).isTrue();
    }
}
