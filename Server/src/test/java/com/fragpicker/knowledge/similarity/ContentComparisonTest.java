package com.fragpicker.knowledge.similarity;

import com.fragpicker.knowledge.index.VectorCodec;
import com.fragpicker.knowledge.similarity.ContentComparison.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;

class ContentComparisonTest {
    private Profile profile(long id, String text, List<Chunk> chunks, String... hashes) {
        List<Frame> frames = new ArrayList<>();
        for (String hash : hashes) frames.add(new Frame(frames.size()*1000L, hash.repeat(64), hashes.length));
        return new Profile(new ResourceMatchMapper.Source(id, null, null, null), frames,
                List.of(new Sentence(0, 1000, text, 1, false)), chunks);
    }

    private Chunk chunk(int ordinal, String text, int axis) {
        float[] v = new float[512];
        v[axis] = 1;
        return new Chunk(ordinal, "TRANSCRIPT", 1000L*ordinal, 1000L*(ordinal+1), text, VectorCodec.encode(v), 1);
    }

    @Test void extractsLiteralExamplesAndConditionsEvenWithPerfectCosine() {
        String common = "缓存能减少查询次数";
        var old = profile(1, "", List.of(chunk(0, common, 0)));
        String text = common + "。如果库存变化频繁，应缩短有效期。例如：商品列表缓存。";
        var now = profile(2, "", List.of(chunk(0, text, 0)));
        var pair = ContentComparison.compare(now, old).passages().getFirst();
        assertThat(pair.status()).isEqualTo("CHECK_DIFFERENCES");
        assertThat(pair.differences()).extracting(PassageDelta::kind)
                .containsExactlyInAnyOrder(PassageDelta.Kind.EXAMPLE, PassageDelta.Kind.CONDITION);
        for (var hint : pair.differences()) assertThat(text).contains(hint.quote());
        assertThat(ContentComparison.compare(old, now).passages().getFirst().differences()).isEmpty();
    }

    @Test void ignoresMovedExamplesAndDeduplicatesWidthVariantsAcrossSampledEvidence() {
        var old = profile(1, "", List.of(chunk(0, "预热烤箱", 0),
                new Chunk(1, "OCR", 500, 500, "例如：法棍", new byte[1], 2)));
        var now = profile(2, "", List.of(chunk(0, "例如:法棍。烤箱设置为１８０度。烤箱设置为180度", 0)));
        var result = ContentComparison.compare(now, old);
        assertThat(result.invalidVectors()).isTrue();
        assertThat(result.passages().getFirst().differences())
                .containsExactly(new PassageDelta(PassageDelta.Kind.VALUE, "烤箱设置为１８０度"));
    }

    @Test void flagsPolarityAndDecimalChangesWithoutCallingThemContradictions() {
        var old = profile(1, "", List.of(chunk(0, "支持批量查询。等待2.5秒", 0)));
        var now = profile(2, "", List.of(chunk(0, "不支持批量查询。等待2.6秒", 0)));
        var pair = ContentComparison.compare(now, old).passages().getFirst();
        assertThat(pair.differences()).containsExactlyInAnyOrder(
                new PassageDelta(PassageDelta.Kind.POLARITY, "不支持批量查询"),
                new PassageDelta(PassageDelta.Kind.VALUE, "等待2.6秒"));
        assertThat(pair.differences().toString()).doesNotContain("批量查询");
        assertThat(ContentComparison.compare(old, old).passages().getFirst().differences()).isEmpty();
    }

    @Test void flatOrRepeatedFramesAndTinyTranscriptsAreNotProof() {
        var a = profile(1, "大家好", List.of(), "0", "f");
        assertThat(ContentComparison.compare(a,a).relation()).isEqualTo("INSUFFICIENT");
        var b = profile(2, "", List.of(), "a","a","a");
        assertThat(ContentComparison.compare(b,b).relation()).isEqualTo("NO_STRONG_MATCH");
    }

    @Test void alignsOrderedFramesWithoutReusingThem() {
        var a = profile(1, "", List.of(), "a","5","3");
        var b = profile(2, "", List.of(), "c","a","5","3");
        var result = ContentComparison.compare(a,b);
        assertThat(result.relation()).isEqualTo("SIMILAR_CONTENT");
        assertThat(result.framePairs()).hasSize(3);
        assertThat(result.framePairs().getFirst().referenceMs()).isEqualTo(1000);
        assertThat(result.frameScore()).isEqualTo(6.0/7);
        assertThat(ContentComparison.compare(a,profile(3,"",List.of(),"3","5","a")).framePairs()).hasSize(1);
    }

    @Test void distinguishesChangedConditionsFromNovelCasesAndIgnoresBrokenVectors() {
        var old = profile(1, "半径为十的圆，计算面积", List.of(chunk(0,"半径10",0)));
        var current = profile(2, "半径为十的圆计算面积！", List.of(chunk(0,"半径20",0), chunk(1,"新例子",1),
                new Chunk(2, "OCR", 3000, 3000, "损坏", new byte[2], 150)));
        var result = ContentComparison.compare(current, old);
        assertThat(result.transcriptScore()).isEqualTo(1);
        assertThat(result.knowledgeScore()).isEqualTo(.75);
        assertThat(result.sampled()).isTrue();
        assertThat(result.invalidVectors()).isTrue();
        assertThat(result.passages()).extracting(Alignment::status).containsExactly("CHECK_DIFFERENCES","POSSIBLE_ADDITION");
        assertThat(result.passages().getLast().current().startMs()).isEqualTo(1000);
    }
}
