package retrievaleval;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.Test;

/** A judgment that failed is no grade: it is removed from every variant's list before the judged measures, and h questions with one are undetermined. */
class UnjudgedTest {

    private final UUID source = UUID.nameUUIDFromBytes("source".getBytes());
    private final UUID failed = UUID.nameUUIDFromBytes("failed".getBytes());
    private final UUID other = UUID.nameUUIDFromBytes("other".getBytes());

    private RunData data() {
        RunData data = new RunData();
        data.config = new EvalConfig();
        data.questions.add(new Question("a-1", QuestionType.FACTUAL, "Q", List.of(source), 0.1, 0.1, 1));
        Map<UUID, Judging.Judgment> judged = new LinkedHashMap<>();
        judged.put(source, new Judging.Judgment(2, "answers"));
        judged.put(failed, new Judging.Judgment(-1, "no usable grade"));
        judged.put(other, new Judging.Judgment(0, "no"));
        data.judgments.put("a-1", judged);
        return data;
    }

    private static Map<String, List<Fusion.Ranked>> list(String id, UUID... ids) {
        Map<String, List<Fusion.Ranked>> m = new LinkedHashMap<>();
        m.put(id, java.util.Arrays.stream(ids).map(i -> new Fusion.Ranked(i, 1)).toList());
        return m;
    }

    @Test
    void aFailedPassageIsRemovedFromThePooledAndGradedMeasuresNotCountedAsNotRelevant() {
        RunData data = data();
        data.lists.put("X", list("a-1", failed, source, other));
        data.lists.put("Y", list("a-1", source, other, failed));
        Evaluation eval = new Evaluation(data);

        assertThat(eval.rankedJudged("X", data.questions.get(0))).containsExactly(source, other);
        for (String v : List.of("X", "Y")) {
            assertThat(eval.value(Evaluation.Metric.MRR10_POOLED, v, data.questions.get(0))).as(v).isEqualTo(1.0);
            assertThat(eval.value(Evaluation.Metric.HIT1_POOLED, v, data.questions.get(0))).as(v).isEqualTo(1.0);
            assertThat(eval.value(Evaluation.Metric.NDCG10, v, data.questions.get(0))).as(v).isEqualTo(1.0);
            assertThat(eval.value(Evaluation.Metric.RECALL5_POOLED, v, data.questions.get(0))).as(v).isEqualTo(1.0);
        }
        // strict measures need no judgment and keep the list as it is
        assertThat(eval.value(Evaluation.Metric.MRR10_STRICT, "X", data.questions.get(0))).isEqualTo(0.5);
        assertThat(eval.value(Evaluation.Metric.MRR10_STRICT, "Y", data.questions.get(0))).isEqualTo(1.0);
        assertThat(eval.grades(data.questions.get(0))).doesNotContainKey(failed);
    }

    @Test
    void theShareOfTheTopTenThatFailedIsCountedPerVariant() {
        RunData data = data();
        data.lists.put("X", list("a-1", failed, source, other, other));
        data.lists.put("Y", list("a-1", source, other));
        Evaluation eval = new Evaluation(data);

        assertThat(eval.failedShare("X", 10)).isEqualTo(0.25);
        assertThat(eval.failedShare("Y", 10)).isZero();
        assertThat(eval.failedShare("X", 1)).isEqualTo(1.0);

        data.failures.add(new Failures.Count("judgments", 1, 3));
        StringBuilder text = new StringBuilder();
        Report.failures(text, data, data.config);
        assertThat(text.toString()).contains("removed from the lists of every variant", "left out of the AUC").doesNotContain("is left out of the measures");
    }

    @Test
    void anUnanswerableQuestionWhosePoolHasAFailedPassageIsUndeterminedAndNotInTheAuc() {
        RunData data = data();
        data.questions.add(new Question("h-1", QuestionType.UNANSWERABLE, "None", List.of(other), 0, 0, 1));
        data.questions.add(new Question("h-2", QuestionType.UNANSWERABLE, "None", List.of(other), 0, 0, 1));
        data.judgments.put("h-1", Map.of(failed, new Judging.Judgment(-1, "no usable grade"), other, new Judging.Judgment(0, "no")));
        data.judgments.put("h-2", Map.of(other, new Judging.Judgment(0, "no")));
        Map<String, List<Fusion.Ranked>> m = list("a-1", source);
        m.put("h-1", List.of(new Fusion.Ranked(other, 0.9)));
        m.put("h-2", List.of(new Fusion.Ranked(other, 0.2)));
        data.lists.put("X", m);
        Evaluation eval = new Evaluation(data);

        assertThat(eval.undetermined()).extracting(Question::id).containsExactly("h-1");
        Evaluation.Separation s = eval.separation("X");
        assertThat(s.unanswerableScores()).containsExactly(0.2);
        assertThat(s.auc().mean()).as("the answerable 1.0 beats the one determined unanswerable 0.2").isEqualTo(1.0);
    }

    @Test
    void rerankingAHitThatIsNotInTheCorpusFailsWithAMessageNotANullPointer() {
        Corpus corpus = TestSupport.corpus(2);
        Variants variants = new Variants(null, null, corpus, TestSupport.smallConfig(), null);
        UUID stranger = UUID.randomUUID();
        Variants.Result base = new Variants.Result(List.of(new Fusion.Ranked(corpus.passages.get(0).id(), 1), new Fusion.Ranked(stranger, 0.5)), 0, 0);

        assertThatThrownBy(() -> variants.reranked(base, "query")).isInstanceOf(IllegalStateException.class)
                .hasMessageContaining(stranger.toString()).hasMessageContaining("not in the evaluated corpus");
    }
}
