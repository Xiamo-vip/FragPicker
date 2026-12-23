package com.fragpicker.ingestion;

/** A contextual illustration, not evidence that a transcript claim is visible in the frame. */
final class VisualFrameLocator {
    static final long MAX_DISTANCE_MS = 10_000;
    enum Relation { EXACT, IN_INTERVAL, NEARBY, UNAVAILABLE }
    record Selection(Relation relation, Long distanceMs, VisualReadMapper.Row row) {}

    static boolean valid(long id, long start, Long end) {
        return id > 0 && start >= 0 && (end == null || end > start);
    }

    static Selection locate(VisualReadMapper read, long owner, long id, long start, Long end) {
        if (!valid(id, start, end)) throw new IllegalArgumentException("Invalid source interval");
        var after = read.frameAtOrAfter(owner, id, start);
        if (after != null && after.atMs() == start) return new Selection(Relation.EXACT, 0L, after);
        if (after != null && end != null && after.atMs() < end)
            return new Selection(Relation.IN_INTERVAL, 0L, after);

        var before = read.frameBefore(owner, id, start);
        long beforeDistance = before == null ? Long.MAX_VALUE : start - before.atMs();
        // Millisecond intervals are half-open: a frame exactly at end is one ms outside.
        long afterDistance = after == null ? Long.MAX_VALUE : after.atMs() - (end == null ? start : end - 1);
        var nearest = beforeDistance <= afterDistance ? before : after;
        long distance = Math.min(beforeDistance, afterDistance);
        if (nearest == null || distance > MAX_DISTANCE_MS)
            return new Selection(Relation.UNAVAILABLE, null, null);
        return new Selection(Relation.NEARBY, distance, nearest);
    }
}
