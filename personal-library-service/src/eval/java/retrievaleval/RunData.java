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
    double spent;
    String variantOfFilter;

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
