package com.fragpicker.review;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fragpicker.common.api.ApiException;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;

class ReviewCardValidationTest {
    private final ObjectMapper json=new ObjectMapper();
    @Test void unicodeLimitsUseCodePointsRatherThanUtf16Units(){
        assertThat(ReviewCardService.text("  "+"星".repeat(500)+"  ",500)).hasSize(500);
        assertThat(ReviewCardService.text("🌠".repeat(500),500).codePointCount(0,1000)).isEqualTo(500);
        assertThatThrownBy(()->ReviewCardService.text("🌠".repeat(501),500)).isInstanceOf(ApiException.class);
    }
    @Test void emptyNullNulAndMalformedUnicodeAreRejected(){
        for(String s:new String[]{null," ","\u0000","a\ud800","a\udfff"})
            assertThatThrownBy(()->ReviewCardService.text(s,500)).isInstanceOf(ApiException.class);
    }
    @Test void exactIdsRejectCoercionAndOverflow()throws Exception{
        for(String value:new String[]{"1.5","1.0","\"1\"","true","9223372036854775808","{}","[]"})
            assertThatThrownBy(()->json.readValue("{\"segmentId\":"+value+"}",ReviewCardService.Create.class)).isInstanceOf(com.fasterxml.jackson.core.JsonProcessingException.class);
        assertThat(json.readValue("{\"segmentId\":9223372036854775807}",ReviewCardService.Create.class).segmentId()).isEqualTo(Long.MAX_VALUE);
        assertThatThrownBy(()->json.readValue("{\"revision\":1.5}",ReviewCardService.Edit.class)).isInstanceOf(com.fasterxml.jackson.core.JsonProcessingException.class);
    }
    @Test void allTextBearingRecordsRedactTheirDebugRepresentation(){
        assertThat(new ReviewCardService.Create(1L,"request","secret","secret").toString()).doesNotContain("secret");
        assertThat(new ReviewCardService.Edit(1L,"secret","secret").toString()).doesNotContain("secret");
        assertThat(new ReviewCardMapper.Evidence("OCR",0,0,0,"secret",false,true).toString()).doesNotContain("secret");
    }
}
