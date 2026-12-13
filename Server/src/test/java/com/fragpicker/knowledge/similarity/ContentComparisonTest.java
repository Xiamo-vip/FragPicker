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
