package com.fragpicker.knowledge.search;

import java.time.LocalDate;

/** Created by the service from the authenticated owner; never accepted as a request body. */
public record SearchScope(long userId, String query, LocalDate fromDate, LocalDate toDate, String category, String author, String keyword, int limit,
                            String intentKind, String intentKeyword, String platform, Long topicId) {
    public SearchScope(long userId, String query, LocalDate fromDate, LocalDate toDate, String category, String author, String keyword,
                       int limit, String intentKind, String intentKeyword) {
        this(userId, query, fromDate, toDate, category, author, keyword, limit, intentKind, intentKeyword, null, null);
    }
    public SearchScope(long userId, String query, LocalDate fromDate, LocalDate toDate, String category, String author, String keyword, int limit) {
        this(userId, query, fromDate, toDate, category, author, keyword, limit, null, null);
    }
    @Override public String toString() { return "SearchScope[query=REDACTED, filters=REDACTED]"; }
    public java.util.List<String> platformHosts() {
        if (platform == null) return java.util.List.of();
        var choice = SearchPlatform.valueOf(platform);
        return choice == SearchPlatform.OTHER ? SearchPlatform.knownHosts() : choice.hosts();
    }
}
