package com.fragpicker.usage;

import com.fragpicker.integration.chat.ChatModelProperties;
import java.math.BigDecimal;
import java.time.*;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;

class UsagePropertiesTest {
    private ChatModelProperties chat(String model){return new ChatModelProperties(true,"http://localhost:8181","fixture-only",model,Duration.ofSeconds(60),128);}
    @Test void missingOrDifferentModelRatesAreUnknownNotZero(){
        var missing=new UsageProperties("CNY","",null,null,32768).quote(chat("fixture"));assertThat(missing.priced()).isFalse();assertThat(missing.perRequestReserve()).isNull();
        var mismatched=new UsageProperties("CNY","other",BigDecimal.ONE,BigDecimal.TEN,32768).quote(chat("fixture"));assertThat(mismatched.inputPerMillion()).isNull();
    }
    @Test void ratesUseUpwardDecimalRoundingAndExplicitFreePricesAreDistinctFromUnknown(){
        assertThat(UsageProperties.cost(1,0,new BigDecimal("0.00000001"),BigDecimal.ONE)).isEqualByComparingTo("0.00000001");
        var free=new UsageProperties("CNY","fixture",BigDecimal.ZERO,BigDecimal.ZERO,32768).quote(chat("fixture"));assertThat(free.priced()).isTrue();assertThat(free.perRequestReserve()).isEqualByComparingTo("0");
    }
    @Test void fingerprintNormalizesDecimalScaleAndChangesWithProviderModelBoundsOrRates(){
        var a=new UsageProperties("CNY","fixture",new BigDecimal("1"),new BigDecimal("2"),32768);
        var same=new UsageProperties("CNY","fixture",new BigDecimal("1.000"),new BigDecimal("2.0"),32768);
        assertThat(a.quote(chat("fixture")).fingerprint()).isEqualTo(same.quote(chat("fixture")).fingerprint());
        assertThat(a.quote(chat("other")).fingerprint()).isNotEqualTo(a.quote(chat("fixture")).fingerprint());
        assertThat(new UsageProperties("CNY","fixture",BigDecimal.TEN,BigDecimal.TEN,32768).quote(chat("fixture")).fingerprint()).isNotEqualTo(a.quote(chat("fixture")).fingerprint());
        assertThat(new UsageProperties("CNY","fixture",BigDecimal.ONE,new BigDecimal("2"),65536).quote(chat("fixture")).fingerprint()).isNotEqualTo(a.quote(chat("fixture")).fingerprint());
    }
    @Test void invalidPartialNegativeOrOverprecisePricesFailFast(){
        assertThatThrownBy(()->new UsageProperties("CNY","fixture",BigDecimal.ONE,null,32768).validate()).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(()->new UsageProperties("CNY","fixture",BigDecimal.ONE.negate(),BigDecimal.ONE,32768).validate()).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(()->new UsageProperties("CNY","fixture",new BigDecimal("0.000000001"),BigDecimal.ONE,32768).validate()).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(()->new UsageProperties("CNY","fixture",null,null,0).validate()).isInstanceOf(IllegalStateException.class);
    }
    @Test void midnightUsesBeijingAdmissionDayNotUtcDay(){
        var before=Instant.parse("2026-10-06T15:59:59Z");var after=Instant.parse("2026-10-06T16:00:00Z");
        assertThat(UsageLedgerService.dayOf(before)).isEqualTo(LocalDate.of(2026,10,6));assertThat(UsageLedgerService.dayOf(after)).isEqualTo(LocalDate.of(2026,10,7));
        assertThat(UsageLedgerService.nextDay(before)).isEqualTo(LocalDateTime.of(2026,10,6,16,0));assertThat(UsageLedgerService.nextDay(after)).isEqualTo(LocalDateTime.of(2026,10,7,16,0));
    }
}
