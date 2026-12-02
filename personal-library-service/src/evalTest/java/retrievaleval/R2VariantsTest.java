package retrievaleval;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The selection of variants, the R2 families, the query-shape rule, and that every X+V3 reranks its own X (R5.1). */
class R2VariantsTest {

    @TempDir
    Path out;

    @Test
    void theShapeRuleCallsAQueryKeywordLikeWithUpToFourDistinctWordsAndNoQuestionMark() {
        assertThat(Variants.isKeywordLike("power query profiling", 4)).isTrue();
        assertThat(Variants.isKeywordLike("Power power Query profiling column", 4)).as("distinct words: four").isTrue();
        assertThat(Variants.isKeywordLike("power query data profiling column", 4)).as("five words").isFalse();
        assertThat(Variants.isKeywordLike("Why anomalies?", 4)).as("a question mark makes it a question").isFalse();
        assertThat(Variants.isKeywordLike("", 4)).isFalse();
    }

    @Test
    void noSelectionIsEveryVariantAndR2IsTheBaselinesPlusTheOptionsAndTheirRerankedTwins() {
        EvalConfig config = new EvalConfig();
        List<String> all = Variants.select(config, List.of());
        assertThat(all).containsAll(Variants.BASIC).contains("R2.w2", "R2.w3", "R2.w5", "R2.shape", "R2.union", "R2.w3+V3", "R2.union+V3",
                "B0.vec+V3", "R2.shape+V3", "B0.rrf", "B0.rrf+V3").doesNotHaveDuplicates();

        config.variants = List.of("r2");
        List<String> r2 = Variants.select(config, List.of());
        assertThat(r2).containsExactlyInAnyOrder("B0", "B0.vec", "B0.txt", "B0.rrf", "CTRL", "V3", "B0.rrf+V3", "B0.vec+V3", "R2.w2", "R2.w3", "R2.w5", "R2.shape",
                "R2.union", "R2.w2+V3", "R2.w3+V3", "R2.w5+V3", "R2.shape+V3", "R2.union+V3");

        config.variants = List.of("R2.w3");
        assertThat(Variants.select(config, List.of())).containsExactly("B0", "B0.vec", "B0.txt", "B0.rrf", "CTRL", "R2.w3", "R2.union");
    }

    @Test
    void anUnknownVariantIsRefusedByName() {
        EvalConfig config = new EvalConfig();
        config.variants = List.of("R2.w9");
        assertThatThrownBy(() -> Variants.select(config, List.of())).isInstanceOf(IllegalArgumentException.class).hasMessageContaining("R2.w9");
    }

    @Test
    void theWeightsAreConfigAndNameTheVariants() {
        EvalConfig config = new EvalConfig();
        config.fusionVectorWeights = new ArrayList<>(List.of(4.0, 2.5));
        assertThat(Variants.r2Plain(config)).containsExactly("B0.vec", "R2.w4", "R2.w2.5", "R2.shape", "R2.union");
        List<Variants.Family> families = Variants.r2Families(config);
        assertThat(families.get(0).baseline()).as("the fusion before R2").isEqualTo("B0.rrf");
        assertThat(families.get(1).baseline()).isEqualTo("B0.rrf+V3");
        assertThat(families.get(1).variants()).containsExactly("B0.vec+V3", "R2.w4+V3", "R2.w2.5+V3", "R2.shape+V3", "R2.union+V3");
    }

    @Test
    void everyRerankedVariantHasABaseThatIsComputedAndTheR2NamesFollowTheSuffixRule() {
        EvalConfig config = new EvalConfig();
        List<String> all = Variants.select(config, List.of());
        for (String name : all) {
            String base = Variants.rerankedBase(name);
            if (base != null) {
                assertThat(all).as(name).contains(base);
            }
        }
        assertThat(Variants.rerankedBase("V3")).isEqualTo("B0");
        assertThat(Variants.rerankedBase("B0.rrf+V3")).isEqualTo("B0.rrf");
        assertThat(Variants.rerankedBase("V2+V4+V3")).isEqualTo("V2+V4");
        assertThat(Variants.rerankedBase("R2.union+V3")).isEqualTo("R2.union");
        assertThat(Variants.rerankedBase("R2.union")).isNull();
    }

    /** R5.1: each X+V3 sends the texts of X's own first candidates to the reranker, and returns exactly those passages. */
    @Test
    void eachRerankedVariantReranksItsOwnCandidateListAndNoSharedOne() {
        Corpus corpus = TestSupport.corpus(30);
        EvalConfig config = new EvalConfig();
        config.rerankCandidates = 5;
        List<UUID> ids = corpus.passages.stream().map(Corpus.Passage::id).toList();
        List<List<UUID>> sent = new ArrayList<>();
        Rerank.Backend recording = (query, documents) -> {
            sent.add(documents.stream().map(d -> ids.stream().filter(id -> corpus.byId.get(id).text().equals(d)).findFirst().orElseThrow()).toList());
            double[] scores = new double[documents.size()];
            for (int i = 0; i < scores.length; i++) {
                scores[i] = i; // reverses the list
            }
            return new Rerank.Answer(scores, 1, 1);
        };
        Rerank rerank = new Rerank(recording, new FileCache(out), new Ledger(), new Budget(0), config, "rerank-2.5");
        List<UUID> firstList = ids.subList(0, 10);
        List<UUID> secondList = ids.subList(10, 20);
        Variants variants = new Variants(null, null, corpus, config, rerank)
                .withExtra("X", (q, t, v, all) -> firstList.stream().map(id -> new Fusion.Ranked(id, 1)).toList())
                .withExtra("Y", (q, t, v, all) -> secondList.stream().map(id -> new Fusion.Ranked(id, 1)).toList());

        Variants.Result x = variants.runOne("X+V3", "q", "query", new float[8]);
        Variants.Result y = variants.runOne("Y+V3", "q", "query", new float[8]);

        assertThat(sent).hasSize(2);
        assertThat(sent.get(0)).isEqualTo(firstList.subList(0, 5));
        assertThat(sent.get(1)).isEqualTo(secondList.subList(0, 5));
        assertThat(x.ranked().stream().map(Fusion.Ranked::chunkId)).containsExactlyInAnyOrderElementsOf(firstList.subList(0, 5));
        assertThat(y.ranked().stream().map(Fusion.Ranked::chunkId)).containsExactlyInAnyOrderElementsOf(secondList.subList(0, 5));
        assertThat(x.ranked().stream().map(Fusion.Ranked::chunkId)).as("the stub reversed it").containsExactlyElementsOf(
                new ArrayList<>(firstList.subList(0, 5)).reversed());
    }

    @Test
    void theDryRunPricesTheR2RerankerCallsAndOnlyForTheSelectedVariants() {
        Corpus corpus = TestSupport.corpus(4);
        EvalConfig config = new EvalConfig();
        config.variants = List.of("r2");
        CostEstimator estimator = new CostEstimator(corpus, config, out);
        List<CostEstimator.Row> rows = estimator.estimate();

        assertThat(rows.stream().filter(r -> r.phase().startsWith("rerank")).map(CostEstimator.Row::phase)).anyMatch(p -> p.contains("1 rerank variants"))
                .anyMatch(p -> p.startsWith("rerank R2") && p.contains("7 reranked R2 variants"));
        assertThat(estimator.render(rows)).contains("R2 rerank, tighter bound");

        EvalConfig basic = new EvalConfig();
        basic.variants = List.of("basic");
        List<CostEstimator.Row> basicRows = new CostEstimator(corpus, basic, out).estimate();
        assertThat(basicRows.stream().map(CostEstimator.Row::phase)).noneMatch(p -> p.startsWith("rerank R2"));
    }
}
