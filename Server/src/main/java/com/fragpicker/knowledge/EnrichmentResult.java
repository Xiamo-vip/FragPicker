package com.fragpicker.knowledge;

import java.util.*;

public record EnrichmentResult(String summary, List<String> points, List<Category> categories, String displayTitle, String introduction, List<Concept> concepts, ClaimExtraction claimExtraction) {
    public record ClaimExtraction(List<com.fragpicker.knowledge.claim.ClaimContent> items,List<com.fragpicker.knowledge.claim.ClaimComparison.Candidate> relations) {
        public ClaimExtraction(List<com.fragpicker.knowledge.claim.ClaimContent> items){this(items,null);}
        public ClaimExtraction {
            if(items==null || items.size()>8 || items.stream().anyMatch(Objects::isNull) || items.stream().distinct().count()!=items.size())throw new IllegalArgumentException("Invalid claim extraction");
            items=List.copyOf(items);
            com.fragpicker.knowledge.claim.ClaimComparison.validate(items,relations,null);
            if(relations!=null)relations=List.copyOf(relations);
        }
        @Override public String toString(){return "ClaimExtraction[REDACTED]";}
    }
    public EnrichmentResult(String summary,List<String> points,List<Category> categories,String displayTitle,String introduction,List<Concept> concepts){
        this(summary,points,categories,displayTitle,introduction,concepts,null);
    }
    public EnrichmentResult(String summary, List<String> points, List<Category> categories, String displayTitle, String introduction) {
        this(summary, points, categories, displayTitle, introduction, List.of());
    }
    public enum ConceptKind { CONCEPT, TERM, PERSON, WORK, EXAMPLE, METHOD, STEP }
    public record Concept(String name, ConceptKind kind, String quote) {
        public Concept {
            if (name == null || kind == null || quote == null || name.isBlank() || name.length() > 128
                    || name.codePoints().anyMatch(Character::isISOControl) || quote.isBlank()
                    || quote.codePointCount(0, quote.length()) > 500
                    || !canonical(quote).contains(canonical(name))) throw new IllegalArgumentException("Invalid concept evidence");
            name = java.text.Normalizer.normalize(name, java.text.Normalizer.Form.NFKC).strip();
            if (name.length() < 2 || name.length() > 128 || name.codePoints().noneMatch(Character::isLetter))
                throw new IllegalArgumentException("Invalid concept name");
            quote = quote.strip();
        }
        public static String canonical(String text) {
            return java.text.Normalizer.normalize(text, java.text.Normalizer.Form.NFKC).strip().replaceAll("\\s+", " ").toLowerCase(Locale.ROOT);
        }
        @Override public String toString() { return "Concept[content=REDACTED]"; }
    }
    // Existing stored knowledge can still be validated without regenerating it.
    public EnrichmentResult(String summary, List<String> points, List<Category> categories) {
        this(summary, points, categories, null, null);
    }
    public enum Category { LEARNING, TECHNOLOGY, LIFESTYLE, HEALTH, FINANCE, ART, ENTERTAINMENT, OTHER }
    public EnrichmentResult {
        if (summary == null || summary.isBlank() || summary.length() > 2000 || points == null || points.isEmpty()
                || points.size() > 8 || points.stream().anyMatch(text -> text == null || text.isBlank() || text.length() > 300)
                || categories == null || categories.isEmpty() || categories.size() > 3 || categories.stream().anyMatch(Objects::isNull)
                || new HashSet<>(categories).size() != categories.size()) throw new IllegalArgumentException("Invalid enrichment result");
        if ((displayTitle == null) != (introduction == null) || displayTitle != null &&
                (displayTitle.isBlank() || displayTitle.codePointCount(0, displayTitle.length()) > 32 || displayTitle.contains("\n") || displayTitle.contains("\r") ||
                 introduction.isBlank() || introduction.codePointCount(0, introduction.length()) > 100 || introduction.contains("\n") || introduction.contains("\r")))
            throw new IllegalArgumentException("Invalid display copy");
        if (concepts == null || concepts.size() > 24 || concepts.stream().anyMatch(Objects::isNull)
                || concepts.stream().map(c -> Concept.canonical(c.name())).distinct().count() != concepts.size())
            throw new IllegalArgumentException("Invalid concepts");
        points = List.copyOf(points); categories = List.copyOf(categories); concepts = List.copyOf(concepts);
    }
    @Override public String toString() { return "EnrichmentResult[content=REDACTED]"; }
}
