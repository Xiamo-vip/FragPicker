package com.fragpicker.knowledge.search;

import com.fragpicker.knowledge.EnrichmentResult.Category;
import java.time.LocalDate;

public record SearchRequest(String query, LocalDate fromDate, LocalDate toDate, Category category, String author, String keyword, Integer limit,
                            String intentKind, String intentKeyword, String platform,
                            @com.fasterxml.jackson.databind.annotation.JsonDeserialize(using = TopicIdReader.class) Long topicId) {
    public SearchRequest(String query, LocalDate fromDate, LocalDate toDate, Category category, String author, String keyword,
                         Integer limit, String intentKind, String intentKeyword) {
        this(query, fromDate, toDate, category, author, keyword, limit, intentKind, intentKeyword, null, null);
    }
    public SearchRequest(String query, LocalDate fromDate, LocalDate toDate, Category category, String author, String keyword, Integer limit) {
        this(query, fromDate, toDate, category, author, keyword, limit, null, null);
    }
    @Override public String toString() { return "SearchRequest[query=REDACTED, filters=REDACTED]"; }

    public static final class TopicIdReader extends com.fasterxml.jackson.databind.JsonDeserializer<Long> {
        @Override public Long deserialize(com.fasterxml.jackson.core.JsonParser p,
                com.fasterxml.jackson.databind.DeserializationContext context) throws java.io.IOException {
            if (p.currentToken() != com.fasterxml.jackson.core.JsonToken.VALUE_NUMBER_INT)
                throw com.fasterxml.jackson.databind.JsonMappingException.from(p, "topicId must be an integer");
            return p.getLongValue();
        }
    }
}
