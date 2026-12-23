package com.fragpicker.offline;

import com.fragpicker.common.api.ApiException;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import static org.assertj.core.api.Assertions.*;

class OfflinePackageRangesTest {
    private final OfflinePackageJobs.File file=new OfflinePackageJobs.File("offline.json","application/json","a".repeat(64),"0123456789".getBytes(StandardCharsets.US_ASCII));
    private final String tag="\""+"a".repeat(64)+"\"";
    @Test void fullResponseHasExactLengthStrongTagAndNoStore(){var r=OfflinePackageRanges.response(file,null,null,null,null,false);assertThat(r.getStatusCode()).isEqualTo(HttpStatus.OK);assertThat(r.getBody()).isEqualTo(file.bytes());assertThat(r.getHeaders().getContentLength()).isEqualTo(10);assertThat(r.getHeaders().getETag()).isEqualTo(tag);assertThat(r.getHeaders().getCacheControl()).isEqualTo("no-store");assertThat(r.getHeaders().getFirst("X-Content-Type-Options")).isEqualTo("nosniff");}
    @Test void supportsInclusiveClosedOpenAndSuffixRangesWithClamping(){for(String range:new String[]{"bytes=2-4","bytes=2-","bytes=-3","bytes=8-999"}){var r=OfflinePackageRanges.response(file,range,tag,null,null,false);assertThat(r.getStatusCode()).isEqualTo(HttpStatus.PARTIAL_CONTENT);assertThat(r.getHeaders().getContentLength()).isEqualTo(r.getBody().length);}assertThat(new String(OfflinePackageRanges.response(file,"bytes=2-4",tag,null,null,false).getBody(),StandardCharsets.US_ASCII)).isEqualTo("234");assertThat(OfflinePackageRanges.response(file,"bytes=2-4",tag,null,null,false).getHeaders().getFirst("Content-Range")).isEqualTo("bytes 2-4/10");}
    @Test void invalidMultirangeOverflowAndBeyondEndAre416(){for(String s:new String[]{"bytes=10-","bytes=5-2","bytes=0-1,3-4","bytes=-0","bits=0-1","bytes=99999999999999999999999-","bytes=-1-2",""})assertThatThrownBy(()->OfflinePackageRanges.response(file,s,tag,null,null,false)).isInstanceOf(OfflinePackageRanges.InvalidRange.class);}
    @Test void strongPreconditionRejectsWeakWrongOrUnquotedTagsButAllowsLists(){for(String s:new String[]{"wrong","\"wrong\"","W/"+tag})assertThatThrownBy(()->OfflinePackageRanges.response(file,"bytes=0-2",s,null,null,false)).isInstanceOfSatisfying(ApiException.class,e->assertThat(e.status()).isEqualTo(HttpStatus.PRECONDITION_FAILED));assertThat(OfflinePackageRanges.response(file,null,"\"wrong\", "+tag,null,null,false).getStatusCode()).isEqualTo(HttpStatus.OK);}
    @Test void changedOrWeakIfRangeReturnsFull200AndMatchingTagResumes(){assertThat(OfflinePackageRanges.response(file,"bytes=2-",null,"\"old\"",null,false).getStatusCode()).isEqualTo(HttpStatus.OK);assertThat(OfflinePackageRanges.response(file,"bytes=2-",null,"W/"+tag,null,false).getStatusCode()).isEqualTo(HttpStatus.OK);assertThat(OfflinePackageRanges.response(file,"bytes=2-",null,tag,null,false).getStatusCode()).isEqualTo(HttpStatus.PARTIAL_CONTENT);}
    @Test void conditionalGetAndHeadNeverReturnPartialBodies(){var r=OfflinePackageRanges.response(file,null,null,null,"W/"+tag,false);assertThat(r.getStatusCode()).isEqualTo(HttpStatus.NOT_MODIFIED);assertThat(r.getBody()).isNull();var h=OfflinePackageRanges.response(file,"bytes=2-4",tag,null,null,true);assertThat(h.getStatusCode()).isEqualTo(HttpStatus.OK);assertThat(h.getBody()).isNull();assertThat(h.getHeaders().getContentLength()).isEqualTo(10);}
}
