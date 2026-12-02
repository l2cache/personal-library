package retrievaleval;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.Test;

/** Which variant is compared with which baseline, the parity warning, and the held-out half of the retriever's variant. */
class FamiliesTest {

    private static Variants.Family family(String baseline) {
        return Variants.FAMILIES.stream().filter(f -> f.baseline().equals(baseline)).findFirst().orElseThrow();
    }

    @Test
    void indexSideVariantsAreComparedWithCtrlAndNeverWithB0() {
        assertThat(family(Variants.CONTROL).variants()).containsExactly("V1", "V2", "V4", "V2+V4");
        assertThat(family(Variants.B0).variants()).as("only the reranker starts from production's own list").containsExactly("V3");
    }

    @Test
    void rerankCombinationsAreComparedWithCtrlPlusV3() {
        assertThat(family(Variants.CONTROL_RERANKED).variants()).containsExactly("V1+V3", "V2+V3", "V4+V3", "V2+V4+V3");
        assertThat(Variants.BASIC).contains(Variants.CONTROL_RERANKED);
    }

    @Test
    void prefixAndContextAreAlsoComparedWithTheReEmbeddedOriginal() {
        assertThat(family(Variants.V0).variants()).containsExactly("V1", "V2");
        assertThat(Variants.BASIC).contains(Variants.V0);
    }

    @Test
    void everyBaselineIsAVariantThatIsBuiltAndNoVariantIsItsOwnBaseline() {
        for (Variants.Family f : Variants.FAMILIES) {
            assertThat(Variants.BASIC).as(f.title()).contains(f.baseline()).containsAll(f.variants());
            assertThat(f.variants()).doesNotContain(f.baseline());
        }
        assertThat(Variants.FAMILIES).extracting(Variants.Family::baseline).doesNotHaveDuplicates();
    }

    @Test
    void theBaselinesAndLegDiagnosticsAreNotCandidatesForProduction() {
        assertThat(Variants.DIAGNOSTIC).contains(Variants.CONTROL, Variants.V0, Variants.CONTROL_RERANKED, Variants.B0_VECTOR, Variants.B0_TEXT, Variants.B0_RRF,
                Variants.V4_ONLY);
        assertThat(Variants.DIAGNOSTIC).doesNotContain(Variants.B0, "V1", "V2", "V3", "V4");
    }

    @Test
    void aParityFigureUnder98PercentGivesAWarningWithTheReasonAndTheThreeFiguresAreShown() {
        RunData data = new RunData();
        data.parityVector = 0.90;
        data.parityText = 1.0;
        data.parityControl = 0.5;
        data.parityUnion = 1.0;
        data.v0MeanCosine = 0.99991;
        data.v0MinCosine = 0.9871;
        StringBuilder md = new StringBuilder();
        Report.parity(md, data);

        String text = md.toString();
        assertThat(text).contains("vector leg 90.0%", "text leg 100.0%", "CTRL against B0.rrf, the fusion before R2) 50.0%", "R2.union against B0) 100.0%", "WARNING: a parity figure is under 98%",
                "HNSW", "halfvec", "never with B0", "mean cosine 0.99991", "minimum 0.98710");
    }

    @Test
    void noWarningWhenEveryFigureIsAtLeast98PercentAndNothingWhenNotMeasured() {
        RunData data = new RunData();
        data.parityVector = 0.98;
        data.parityText = 1.0;
        data.parityControl = 0.99;
        data.parityUnion = 1.0;
        StringBuilder md = new StringBuilder();
        Report.parity(md, data);
        assertThat(md.toString()).contains("vector leg 98.0%").doesNotContain("WARNING");

        StringBuilder none = new StringBuilder();
        Report.parity(none, new RunData());
        assertThat(none.toString()).isEmpty();
    }

    // ----- the held-out half

    private static Question question(int n, QuestionType type) {
        return new Question("a-" + n, type, "Question " + n, List.of(UUID.nameUUIDFromBytes(("s" + n).getBytes())), 0.1, 0.1, 1);
    }

    private static RunData runData(int answerable) {
        RunData data = new RunData();
        data.config = new EvalConfig();
        for (int i = 0; i < answerable; i++) {
            data.questions.add(question(i, QuestionType.FACTUAL));
        }
        data.questions.add(new Question("h-1", QuestionType.UNANSWERABLE, "Nothing", List.of(UUID.randomUUID()), 0, 0, 1));
        return data;
    }

    @Test
    void theHalvesAreDisjointCoverTheAnswerableQuestionsAndFollowTheSeed() {
        RunData data = runData(21);
        EvalPipeline.split(data);

        assertThat(data.selectionHalf).hasSize(10);
        assertThat(data.measurementHalf).hasSize(11);
        assertThat(data.selectionHalf).doesNotContainAnyElementsOf(data.measurementHalf);
        List<String> all = new ArrayList<>(data.selectionHalf);
        all.addAll(data.measurementHalf);
        assertThat(all).doesNotContain("h-1").hasSize(21);

        RunData again = runData(21);
        EvalPipeline.split(again);
        assertThat(again.selectionHalf).isEqualTo(data.selectionHalf);
        RunData other = runData(21);
        other.config.seed = data.config.seed + 1;
        EvalPipeline.split(other);
        assertThat(other.selectionHalf).as("another seed, another split").isNotEqualTo(data.selectionHalf);
    }

    private static List<Fusion.Ranked> sourceFirst(Question q, List<UUID> filler) {
        List<Fusion.Ranked> list = new ArrayList<>();
        list.add(new Fusion.Ranked(q.sources().get(0), 1));
        filler.forEach(f -> list.add(new Fusion.Ranked(f, 0.5)));
        return list;
    }

    private static List<Fusion.Ranked> sourceLast(Question q, List<UUID> filler) {
        List<Fusion.Ranked> list = new ArrayList<>();
        filler.forEach(f -> list.add(new Fusion.Ranked(f, 0.5)));
        list.add(new Fusion.Ranked(q.sources().get(0), 0.1));
        return list;
    }

    @Test
    void theVariantForTheRetrieverIsChosenOnTheSelectionHalfOnly() {
        RunData data = runData(20);
        EvalPipeline.split(data);
        List<UUID> filler = new ArrayList<>();
        for (int i = 0; i < 12; i++) {
            filler.add(UUID.randomUUID());
        }
        // GOOD finds the source at rank 1 on the selection half and last on the measurement half; BAD the opposite way round,
        // and BAD is better over all the questions together on recall at 10 only through the measurement half
        Map<String, List<Fusion.Ranked>> good = new LinkedHashMap<>();
        Map<String, List<Fusion.Ranked>> bad = new LinkedHashMap<>();
        Map<String, List<Fusion.Ranked>> base = new LinkedHashMap<>();
        for (Question q : data.questions) {
            boolean selection = data.selectionHalf.contains(q.id());
            good.put(q.id(), selection ? sourceFirst(q, filler) : sourceLast(q, filler));
            bad.put(q.id(), selection ? sourceLast(q, filler) : sourceFirst(q, filler));
            base.put(q.id(), sourceLast(q, filler));
        }
        data.lists.put(Variants.B0, base);
        data.lists.put("GOOD", good);
        data.lists.put("BAD", bad);

        assertThat(EvalPipeline.bestVariant(data)).isEqualTo("GOOD");

        // swap the halves' roles: now BAD is the one that is better on the selection half
        data.lists.put("GOOD", bad);
        data.lists.put("BAD", good);
        assertThat(EvalPipeline.bestVariant(data)).isEqualTo("BAD");
    }

    @Test
    void withoutASplitEveryAnswerableQuestionDecides() {
        RunData data = runData(6);
        List<UUID> filler = List.of(UUID.randomUUID(), UUID.randomUUID());
        Map<String, List<Fusion.Ranked>> first = new LinkedHashMap<>();
        Map<String, List<Fusion.Ranked>> last = new LinkedHashMap<>();
        for (Question q : data.questions) {
            first.put(q.id(), sourceFirst(q, filler));
            last.put(q.id(), sourceLast(q, filler));
        }
        data.lists.put(Variants.B0, last);
        data.lists.put("X", first);
        assertThat(EvalPipeline.bestVariant(data)).isEqualTo("X");
    }

    @Test
    void theChosenListIsLeftOutOfTheGeneralTablesAndReportedOnTheMeasurementHalf() {
        RunData data = runData(20);
        EvalPipeline.split(data);
        data.variantOfFilter = "V2";
        data.lists.put("B0", new LinkedHashMap<>());
        data.lists.put("V2+F(port)", new LinkedHashMap<>());
        data.lists.put("B0+F(port)", new LinkedHashMap<>());
        Evaluation eval = new Evaluation(data);

        assertThat(eval.selectedName()).isEqualTo("V2+F(port)");
        assertThat(eval.isSelected("V2+F(port)")).isTrue();
        assertThat(eval.isSelected("B0+F(port)")).isFalse();
        assertThat(eval.headline()).containsKeys("B0", "B0+F(port)").doesNotContainKey("V2+F(port)");

        data.variantOfFilter = Variants.B0;
        assertThat(new Evaluation(data).selectedName()).isNull();
    }

    @Test
    void theHeldOutValuesAreThoseOfTheMeasurementHalf() {
        RunData data = runData(10);
        EvalPipeline.split(data);
        Evaluation eval = new Evaluation(data);
        double[] values = new double[eval.answerable.size()];
        for (int i = 0; i < values.length; i++) {
            values[i] = data.measurementHalf.contains(eval.answerable.get(i).id()) ? 1 : 0;
        }
        double[] held = eval.heldOut(values);
        assertThat(held).hasSize(data.measurementHalf.size()).containsOnly(1.0);
    }
}
