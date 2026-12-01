package retrievaleval;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Failed outputs: never a silent grade, degraded above 1 percent, aborted above 5 percent. */
class FailuresTest {

    private final EvalConfig config = new EvalConfig();

    @Test
    void thePercentLimitsAreInclusiveOfTheLimitAndNothingFailedIsFine() {
        assertThat(Failures.level(new Failures.Count("judgments", 0, 0), config)).isEqualTo(Failures.Level.OK);
        assertThat(Failures.level(new Failures.Count("judgments", 0, 1000), config)).isEqualTo(Failures.Level.OK);
        assertThat(Failures.level(new Failures.Count("judgments", 10, 1000), config)).as("exactly 1 percent is not more than 1 percent")
                .isEqualTo(Failures.Level.OK);
        assertThat(Failures.level(new Failures.Count("judgments", 11, 1000), config)).isEqualTo(Failures.Level.DEGRADED);
        assertThat(Failures.level(new Failures.Count("judgments", 50, 1000), config)).as("exactly 5 percent is degraded, not aborted")
                .isEqualTo(Failures.Level.DEGRADED);
        assertThat(Failures.level(new Failures.Count("judgments", 51, 1000), config)).isEqualTo(Failures.Level.ABORT);
        assertThat(Failures.level(new Failures.Count("contexts", 1, 1), config)).isEqualTo(Failures.Level.ABORT);
    }

    @Test
    void theWorstKindDecidesAndEachKindIsJudgedOnItsOwnTotal() {
        List<Failures.Count> counts = List.of(new Failures.Count("judgments", 1, 1000), new Failures.Count("contexts (V2)", 20, 1000),
                new Failures.Count("doc2query outputs (V4)", 0, 1000));
        assertThat(Failures.worst(counts, config)).isEqualTo(Failures.Level.DEGRADED);
        assertThat(Failures.worst(List.of(new Failures.Count("a", 1, 1000)), config)).isEqualTo(Failures.Level.OK);
        assertThat(Failures.worst(List.of(), config)).isEqualTo(Failures.Level.OK);
    }

    @Test
    void aKindAboveTheAbortShareStopsTheRunWithTheCounts() {
        List<Failures.Count> counts = List.of(new Failures.Count("judgments", 5, 1000), new Failures.Count("contexts (V2)", 60, 1000));
        assertThatThrownBy(() -> Failures.abortIfNeeded(counts, config)).isInstanceOf(Failures.RunAborted.class)
                .hasMessageContaining("60 of 1000 contexts (V2)").hasMessageContaining("aborted");
        Failures.abortIfNeeded(List.of(new Failures.Count("judgments", 50, 1000)), config); // degraded is not abort
    }

    @Test
    void theLimitsComeFromTheConfigurationSoTheOwnerCanTightenThem() {
        EvalConfig strict = new EvalConfig();
        strict.degradedShare = 0.0;
        strict.abortShare = 0.02;
        assertThat(Failures.level(new Failures.Count("judgments", 1, 1000), strict)).isEqualTo(Failures.Level.DEGRADED);
        assertThat(Failures.level(new Failures.Count("judgments", 21, 1000), strict)).isEqualTo(Failures.Level.ABORT);
    }

    @Test
    void degradedOutranksAShortfallInTheStatusAndTheOtherStatusesAreUnchanged() {
        assertThat(Failures.statusOf(false, false, true)).isEqualTo("COMPLETE_DEGRADED");
        assertThat(Failures.statusOf(true, true, true)).isEqualTo("COMPLETE_DEGRADED");
        assertThat(Failures.statusOf(true, true, false)).isEqualTo("COMPLETE_WITH_SHORTFALL");
        assertThat(Failures.statusOf(false, true, false)).isEqualTo("COMPLETE_BELOW_TARGET");
        assertThat(Failures.statusOf(false, false, false)).isEqualTo("COMPLETE");
    }

    @Test
    void theReportShowsTheCountsAtTheTopWithTheLevel(@TempDir Path out) {
        RunData data = new RunData();
        data.failures.add(new Failures.Count("judgments", 30, 1000));
        data.failures.add(new Failures.Count("contexts (V2)", 0, 500));
        StringBuilder md = new StringBuilder();
        Report.failures(md, data, config);
        assertThat(md.toString()).contains("**Failed model outputs:**", "judgments 30 of 1000 (3.0%) **DEGRADED**", "contexts (V2) 0 of 500 (0.0%).")
                .doesNotContain("ABORT");
        StringBuilder none = new StringBuilder();
        Report.failures(none, new RunData(), config);
        assertThat(none.toString()).isEmpty();
    }

    @Test
    void aJudgmentTheJudgeNeverGradesIsMinusOneAfterThreeTriesAndIsCounted(@TempDir Path out) {
        Corpus corpus = TestSupport.corpus(6);
        Set<UUID> silent = Set.of(corpus.passages.get(1).id(), corpus.passages.get(4).id());
        TestSupport.FakeGateway gateway = new TestSupport.FakeGateway(call -> {
            List<Map<String, Object>> given = passagesOf(call);
            List<Map<String, Object>> graded = new ArrayList<>();
            for (Map<String, Object> p : given) {
                String text = String.valueOf(p.get("text"));
                boolean skip = corpus.passages.stream().anyMatch(c -> silent.contains(c.id()) && c.text().equals(text));
                if (!skip) {
                    graded.add(Map.of("label", p.get("label"), "grade", 2, "rationale", "ok"));
                }
            }
            return Json.write(Map.of("judgments", graded));
        });
        EvalConfig small = TestSupport.smallConfig();
        Llm llm = TestSupport.llm(out, gateway, small, new Budget(0), new Ledger());
        Question q = new Question("a-001", QuestionType.FACTUAL, "What?", List.of(corpus.passages.get(0).id()), 0.1, 0.1, 1);
        java.util.LinkedHashSet<UUID> pool = new java.util.LinkedHashSet<>(corpus.passages.stream().map(Corpus.Passage::id).toList());

        Map<UUID, Judging.Judgment> graded = new Judging(corpus, llm, small).judge("judge", "anthropic", "claude-sonnet-5-5", q, pool);

        assertThat(graded).hasSize(6);
        assertThat(graded.values().stream().filter(j -> j.grade() == -1).count()).isEqualTo(2);
        assertThat(graded.entrySet().stream().filter(e -> e.getValue().grade() == -1).map(Map.Entry::getKey)).containsExactlyInAnyOrderElementsOf(silent);
        assertThat(gateway.count("eval/judge")).as("one batch, three tries").isEqualTo(3);
        long failed = graded.values().stream().filter(j -> j.grade() < 0).count();
        assertThat(Failures.level(new Failures.Count("judgments", failed, graded.size()), small)).isEqualTo(Failures.Level.ABORT);
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> passagesOf(com.personallibrary.model.PromptCall call) {
        return (List<Map<String, Object>>) call.variables().get("passages");
    }
}
