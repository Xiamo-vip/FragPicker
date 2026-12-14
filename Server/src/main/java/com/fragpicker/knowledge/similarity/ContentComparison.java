package com.fragpicker.knowledge.similarity;

import com.fragpicker.knowledge.index.VectorCodec;
import java.math.BigInteger;
import java.text.Normalizer;
import java.util.*;

/** Bounded comparisons of original media evidence only. Never use generated summaries as proof. */
public final class ContentComparison {
    public static final String VERSION = "dh256-dice3-bge-v1";

    public record Frame(long atMs, String dhash, long total) {}
    public record Sentence(long startMs, long endMs, String content, long total, boolean shortened) {
        @Override public String toString() { return "Sentence[redacted]"; }
    }
    public record Chunk(int ordinal, String kind, long startMs, long endMs, String content, byte[] embedding, long total) {
        @Override public String toString() { return "Chunk[" + ordinal + "]"; }
    }
    public record Profile(ResourceMatchMapper.Source source, List<Frame> frames, List<Sentence> sentences, List<Chunk> chunks) {
        boolean sampled() {
            return frames.stream().anyMatch(f -> f.total > frames.size())
                    || sentences.stream().anyMatch(s -> s.shortened || s.total > sentences.size())
                    || chunks.stream().anyMatch(c -> c.total > chunks.size());
        }
    }
    public record Passage(int ordinal, String kind, long startMs, long endMs, String text) {
        Passage(Chunk c) { this(c.ordinal, c.kind, c.startMs, c.endMs, c.content); }
        @Override public String toString() { return "Passage[" + ordinal + "]"; }
    }
    public record Alignment(Passage current, Passage reference, double cosine, String status,
                            List<PassageDelta> differences) {}
    public record FramePair(long currentMs, long referenceMs, int distance) {}
    public record Result(String version, long fragmentId, long referenceId, String relation, boolean sameFile,
                         boolean samePlatformResource, Double frameScore, Double transcriptScore, Double knowledgeScore,
                         boolean sampled, boolean invalidVectors, List<FramePair> framePairs, List<Alignment> passages) {
        boolean comparable() { return !relation.equals("INSUFFICIENT"); }
    }

    private record Point(Chunk chunk, float[] vector) {}

    public static Result compare(Profile a, Profile b) {
        var x = a.source;
        var y = b.source;
        boolean file = x.sha256() != null && x.sha256().equals(y.sha256());
        boolean platform = x.platform() != null && x.platform().equals(y.platform()) && x.resourceKey().equals(y.resourceKey());
        var left = frames(a);
        var right = frames(b);
        var pairs = alignFrames(left, right);
        Double visual = left.isEmpty() || right.isEmpty() ? null : 2.0 * pairs.size() / (left.size() + right.size());
        Double transcript = dice(grams(a), grams(b));
        var first = points(a);
        var second = points(b);
        boolean damaged = first.size() != a.chunks.size() || second.size() != b.chunks.size();
        List<Alignment> passages = new ArrayList<>();
        Double semantic = null;
        if (!first.isEmpty() && !second.isEmpty()) {
            // Also check other reference passages, even those with unreadable embeddings.
            var known = PassageDelta.known(b.chunks);
            double[] reverse = new double[second.size()];
            double sum = 0;
            for (var point : first) {
                int best = 0;
                double score = -2;
                for (int j = 0; j < second.size(); j++) {
                    double value = cosine(point.vector, second.get(j).vector);
                    if (value > score || (value == score && point.chunk.content.equals(second.get(j).chunk.content))) {
                        best = j;
                        score = value;
                    }
                    reverse[j] = Math.max(reverse[j], value);
                }
                sum += Math.max(0, score);
                var previous = second.get(best).chunk;
                // Even very close embeddings may disagree about a number, negation or condition.
                String status = point.chunk.content.strip().equals(previous.content.strip()) ? "IDENTICAL"
                        : score >= .80 ? "CHECK_DIFFERENCES" : "POSSIBLE_ADDITION";
                var differences = status.equals("IDENTICAL") ? List.<PassageDelta>of()
                        : PassageDelta.extract(point.chunk.content, previous.content, known, score >= .80);
                passages.add(new Alignment(new Passage(point.chunk), new Passage(previous), score, status, differences));
            }
            semantic = (sum / first.size() + Arrays.stream(reverse).average().orElseThrow()) / 2;
        }
        String relation;
        if (file) relation = "SAME_FILE";
        else if (platform) relation = "SAME_PLATFORM_RESOURCE";
        else if ((transcript != null && transcript >= .80) || (visual != null && visual >= .75 && pairs.size() >= 3))
            relation = "SIMILAR_CONTENT";
        else if (semantic != null && semantic >= .78) relation = "RELATED_KNOWLEDGE";
        else if (visual == null && transcript == null && semantic == null) relation = "INSUFFICIENT";
        else relation = "NO_STRONG_MATCH";
        return new Result(VERSION, x.id(), y.id(), relation, file, platform, visual, transcript, semantic,
                a.sampled() || b.sampled(), damaged, pairs, passages);
    }

    private static List<Point> points(Profile profile) {
        List<Point> points = new ArrayList<>();
        for (var c : profile.chunks) {
            try { points.add(new Point(c, VectorCodec.decode(c.embedding))); }
            catch (IllegalArgumentException invalid) { /* Report partial evidence rather than fabricating a score. */ }
        }
        return points;
    }

    private static double cosine(float[] a, float[] b) {
        double sum = 0;
        for (int i = 0; i < a.length; i++) sum += (double) a[i] * b[i];
        return Math.clamp(sum, -1, 1);
    }

    private static Set<String> grams(Profile profile) {
        var text = new StringBuilder();
        for (var sentence : profile.sentences) text.append(sentence.content);
        int[] chars = Normalizer.normalize(text, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT)
                .codePoints().filter(Character::isLetterOrDigit).toArray();
        Set<String> result = new HashSet<>();
        for (int i = 2; i < chars.length; i++) result.add(new String(chars, i - 2, 3));
        return result;
    }

    private static Double dice(Set<String> a, Set<String> b) {
        if (Math.min(a.size(), b.size()) < 6) return null;
        return 2.0 * a.stream().filter(b::contains).count() / (a.size() + b.size());
    }

    private static Map<BigInteger, Long> frames(Profile p) {
        Map<BigInteger, Long> useful = new LinkedHashMap<>();
        for (var frame : p.frames) {
            if (!frame.dhash.matches("[0-9a-fA-F]{64}")) continue;
            var hash = new BigInteger(frame.dhash, 16);
            if (hash.bitCount() >= 12 && hash.bitCount() <= 244) useful.putIfAbsent(hash, frame.atMs);
        }
        return useful;
    }

    // Longest ordered one-to-one alignment; repeated freeze frames cannot vote repeatedly.
    private static List<FramePair> alignFrames(Map<BigInteger, Long> a, Map<BigInteger, Long> b) {
        var left = new ArrayList<>(a.keySet());
        var right = new ArrayList<>(b.keySet());
        int[][] dp = new int[left.size()+1][right.size()+1];
        for (int i = 1; i <= left.size(); i++) for (int j = 1; j <= right.size(); j++) {
            int distance = left.get(i-1).xor(right.get(j-1)).bitCount();
            dp[i][j] = distance <= 16 ? dp[i-1][j-1]+1 : Math.max(dp[i-1][j], dp[i][j-1]);
        }
        var result = new ArrayList<FramePair>();
        int i = left.size(), j = right.size();
        while (i > 0 && j > 0) {
            var x = left.get(i-1);
            var y = right.get(j-1);
            int distance = x.xor(y).bitCount();
            if (distance <= 16) {
                result.add(new FramePair(a.get(x), b.get(y), distance));
                i--; j--;
            } else if (dp[i-1][j] >= dp[i][j-1]) i--;
            else j--;
        }
        Collections.reverse(result);
        return result;
    }
}
