package com.fragpicker.ingestion;

import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class VisualFrameLocatorTest {
    private final VisualReadMapper read = mock(VisualReadMapper.class);
    private VisualReadMapper.Row row(long at) {
        return new VisualReadMapper.Row(at, "bucket", "key", "OK", "OCR", "NOT_REQUESTED", null, null);
    }
    private VisualFrameLocator.Selection locate(long start, Long end, Long before, Long after) {
        when(read.frameAtOrAfter(7, 9, start)).thenReturn(after == null ? null : row(after));
        when(read.frameBefore(7, 9, start)).thenReturn(before == null ? null : row(before));
        return VisualFrameLocator.locate(read, 7, 9, start, end);
    }
    @Test void zeroIsAnExactPointAndDoesNotReadPredecessor() {
        var found = locate(0, null, null, 0L);
        assertThat(found.relation()).isEqualTo(VisualFrameLocator.Relation.EXACT);
        assertThat(found.distanceMs()).isZero(); assertThat(found.row().atMs()).isZero();
        verify(read, never()).frameBefore(anyLong(), anyLong(), anyLong());
    }
    @Test void frameInsideIntervalWinsOverCloserFrameBeforeIt() {
        var found = locate(1000, 9000L, 999L, 8000L);
        assertThat(found.relation()).isEqualTo(VisualFrameLocator.Relation.IN_INTERVAL);
        assertThat(found.row().atMs()).isEqualTo(8000); assertThat(found.distanceMs()).isZero();
        verify(read, never()).frameBefore(anyLong(), anyLong(), anyLong());
    }
    @Test void exclusiveEndIsNearbyNotInside() {
        var found = locate(1000, 2000L, 0L, 2000L);
        assertThat(found.relation()).isEqualTo(VisualFrameLocator.Relation.NEARBY);
        assertThat(found.row().atMs()).isEqualTo(2000); assertThat(found.distanceMs()).isEqualTo(1);
    }
    @Test void equalDistancesChooseEarlierFrameDeterministically() {
        var found = locate(1000, null, 500L, 1500L);
        assertThat(found.row().atMs()).isEqualTo(500); assertThat(found.distanceMs()).isEqualTo(500);
    }
    @Test void closerSuccessorWinsOutsideInterval() {
        var found = locate(1000, 2000L, 100L, 2500L);
        assertThat(found.row().atMs()).isEqualTo(2500); assertThat(found.distanceMs()).isEqualTo(501);
    }
    @Test void closerPredecessorWins() {
        var found = locate(1000, null, 800L, 1500L);
        assertThat(found.row().atMs()).isEqualTo(800); assertThat(found.distanceMs()).isEqualTo(200);
    }
    @Test void maximumDistanceIsInclusiveAndTooDistantFrameIsNeverReturned() {
        var found = locate(10000, null, 0L, null);
        assertThat(found.relation()).isEqualTo(VisualFrameLocator.Relation.NEARBY);
        assertThat(found.distanceMs()).isEqualTo(10000);
        var far = locate(10001, null, 0L, null);
        assertThat(far.relation()).isEqualTo(VisualFrameLocator.Relation.UNAVAILABLE);
        assertThat(far.row()).isNull(); assertThat(far.distanceMs()).isNull();
    }
    @Test void noFramesIsExplicitlyUnavailable() {
        var found = locate(0, null, null, null);
        assertThat(found.relation()).isEqualTo(VisualFrameLocator.Relation.UNAVAILABLE);
        assertThat(found.row()).isNull(); assertThat(found.distanceMs()).isNull();
    }
    @Test void onlySuccessorCanBeUsedWithinBound() {
        var found = locate(0, null, null, 10000L);
        assertThat(found.row().atMs()).isEqualTo(10000); assertThat(found.distanceMs()).isEqualTo(10000);
    }
    @Test void longMaximumPointDoesNotOverflow() {
        var found = locate(Long.MAX_VALUE, null, Long.MAX_VALUE - 1, null);
        assertThat(found.row().atMs()).isEqualTo(Long.MAX_VALUE - 1); assertThat(found.distanceMs()).isEqualTo(1);
    }
    @Test void longMaximumExclusiveEndDoesNotOverflowOrPretendToBeInside() {
        var found = locate(Long.MAX_VALUE - 2, Long.MAX_VALUE, null, Long.MAX_VALUE);
        assertThat(found.relation()).isEqualTo(VisualFrameLocator.Relation.NEARBY);
        assertThat(found.distanceMs()).isEqualTo(1);
    }
    @Test void invalidInputsNeverReachMapper() {
        assertThatThrownBy(() -> VisualFrameLocator.locate(read, 7, 0, 0, null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> VisualFrameLocator.locate(read, 7, 9, -1, null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> VisualFrameLocator.locate(read, 7, 9, 1, 1L)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> VisualFrameLocator.locate(read, 7, 9, 1, 0L)).isInstanceOf(IllegalArgumentException.class);
        verifyNoInteractions(read);
    }
}
