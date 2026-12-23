package com.fragpicker.ingestion;

import com.fragpicker.auth.CurrentUser;
import com.fragpicker.common.api.ApiException;
import com.fragpicker.integration.oss.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.http.HttpStatus;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class VisualFrameReferenceControllerTest {
    private final VisualReadMapper read = mock(VisualReadMapper.class);
    private final VisualJobStore jobs = mock(VisualJobStore.class);
    private final OssMediaStorage storage = mock(OssMediaStorage.class);
    private final StaticListableBeanFactory beans = new StaticListableBeanFactory();
    private VisualController controller() { return new VisualController(read, jobs, beans.getBeanProvider(OssMediaStorage.class), false); }
    private void owned() { when(read.state(7, 9)).thenReturn(new VisualReadMapper.State("READY", null, true)); }
    @AfterEach void neverSchedulesWork() { verifyNoInteractions(jobs); }

    @Test void invalidIntervalIsRejectedBeforeReadingOrSigning() {
        assertThatThrownBy(() -> controller().reference(new CurrentUser(7L), 9, -1, null))
                .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.status()).isEqualTo(HttpStatus.BAD_REQUEST));
        assertThatThrownBy(() -> controller().reference(new CurrentUser(7L), 9, 1, 1L)).isInstanceOf(ApiException.class);
        assertThatThrownBy(() -> controller().reference(new CurrentUser(7L), 0, 0, null)).isInstanceOf(ApiException.class);
        verifyNoInteractions(read, storage);
    }
    @Test void missingOrForeignResourceNeverReadsFrameOrSignsIt() {
        assertThatThrownBy(() -> controller().reference(new CurrentUser(8L), 9, 0, null))
                .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.status()).isEqualTo(HttpStatus.NOT_FOUND));
        verify(read).state(8, 9); verifyNoMoreInteractions(read); verifyNoInteractions(storage);
    }
    @Test void unavailableSignerRetainsRealTimestampAndContextOnlyPurpose() {
        owned(); when(read.frameAtOrAfter(7, 9, 1000)).thenReturn(new VisualReadMapper.Row(1200, "b", "k", "OK", "not exposed", "OK", "m", "not exposed"));
        var response = controller().reference(new CurrentUser(7L), 9, 1000, null);
        var body = response.getBody();
        assertThat(response.getHeaders().getCacheControl()).isEqualTo("no-store");
        assertThat(body.purpose()).isEqualTo("CONTEXT_ONLY"); assertThat(body.relation()).isEqualTo("NEARBY");
        assertThat(body.distanceMs()).isEqualTo(200); assertThat(body.maxDistanceMs()).isEqualTo(10000);
        assertThat(body.frame().atMs()).isEqualTo(1200); assertThat(body.frame().image()).isNull();
        verifyNoInteractions(storage);
    }
    @Test void signerFailureDoesNotInventAnImageOrReturnProviderDetails() {
        owned(); beans.addBean("storage", storage);
        when(read.frameAtOrAfter(7, 9, 0)).thenReturn(new VisualReadMapper.Row(0, "b", "k", "OK", "", "NOT_REQUESTED", null, null));
        when(storage.signedFrame(7, 9, "b", "k")).thenThrow(new OssStorageFailure(OssStorageFailure.Code.UNAVAILABLE, true));
        var body = controller().reference(new CurrentUser(7L), 9, 0, null).getBody();
        assertThat(body.relation()).isEqualTo("EXACT"); assertThat(body.frame().image()).isNull();
        assertThat(body.toString()).doesNotContain("bucket", "objectKey", "signature");
    }
    @Test void absentFrameReturnsNoImageAndDoesNotContactSigner() {
        owned(); beans.addBean("storage", storage);
        var body = controller().reference(new CurrentUser(7L), 9, 0, null).getBody();
        assertThat(body.relation()).isEqualTo("UNAVAILABLE"); assertThat(body.frame()).isNull();
        assertThat(body.distanceMs()).isNull(); verifyNoInteractions(storage);
    }
}
