package retrievaleval;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Everything one run produced, as the analysis and the report read it. */
final class RunData {

    Corpus corpus;
    EvalConfig config;
    String status = "COMPLETE";
    List<String> warnings = new ArrayList<>();

    /** The test set: every answerable question and the unanswerable ones that survived the judge. */
    List<Question> questions = new ArrayList<>();
    /** The passages the questions were written from when {@code --source-passages} is set, in order; empty otherwise. */
    List<Corpus.Passage> sourcePassages = new ArrayList<>();
    /** Every candidate of the test set with what happened to it (for the list of source passages). */
    List<QuestionFactory.Candidate> candidates = new ArrayList<>();
    /** Per type: what was generated, dropped and delivered (unanswerable: after the judge's purge). */
    Map<QuestionType, Question.TypeReport> reports = new LinkedHashMap<>();
    /** Unanswerable candidates the judge found an answer for, with the passage that answers them. */
    List<String> answerableAfterAll = new ArrayList<>();

    /** variant -> question id -> ranked passages (best first, up to the candidate depth). */
    Map<String, Map<String, List<Fusion.Ranked>>> lists = new LinkedHashMap<>();
    /** variant -> question id -> milliseconds of the variant's own work in the sequential latency sample. */
    Map<String, Map<String, Long>> millis = new LinkedHashMap<>();
    Map<String, Map<String, Long>> rerankMillis = new LinkedHashMap<>();

    /** question id -> passage -> the primary judge's grade (-1: never graded). */
    Map<String, Map<UUID, Judging.Judgment>> judgments = new LinkedHashMap<>();
    /** The same by the second judge, for the sampled questions only. */
    Map<String, Map<UUID, Judging.Judgment>> judgments2 = new LinkedHashMap<>();

    Map<String, String> promptHashes = new LinkedHashMap<>();
    /** Named checks of the machinery: description -> value. */
    Map<String, Double> fidelity = new LinkedHashMap<>();
    List<String> editedPrompts = new ArrayList<>();
    Ledger ledger;
    UsageAudit audit;
    double spent;
    String variantOfFilter;
    /** Question ids the best variant for the retriever was chosen on, and those it is measured on (the other half). */
    java.util.Set<String> selectionHalf = new java.util.LinkedHashSet<>();
    java.util.Set<String> measurementHalf = new java.util.LinkedHashSet<>();

    /** Failed model outputs by kind (judgments, contexts, generated questions). */
    List<Failures.Count> failures = new ArrayList<>();

    /** Parity of the harness's own legs with production's: share of questions (NaN: not measured). */
    double parityVector = Double.NaN;
    double parityText = Double.NaN;
    double parityControl = Double.NaN;
    /** R2.union (the harness's own pool) against B0 (production's pool): the same passages in the same order. */
    double parityUnion = Double.NaN;
    /** Cosine of the re-embedded original text (V0) with the stored vectors: mean and minimum. */
    double v0MeanCosine = Double.NaN;
    double v0MinCosine = Double.NaN;

    Map<String, List<Fusion.Ranked>> listsOf(String questionId) {
        Map<String, List<Fusion.Ranked>> result = new LinkedHashMap<>();
        lists.forEach((variant, byQuestion) -> {
            List<Fusion.Ranked> list = byQuestion.get(questionId);
            if (list != null) {
                result.put(variant, list);
            }
        });
        return result;
    }
}
