package retrievaleval;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * {@code results.json}: the raw material of every number in the report. Passages are named once ({@code passages}) and
 * referred to by their position there; a ranked list is {@code [passage, score]} pairs, best first; a judgment is
 * {@code [grade, rationale]}. With the questions' sources these are enough to recompute every metric.
 */
final class ResultsJson {

    private ResultsJson() {
    }

    static String build(RunData data, Evaluation eval, IndexBuilder.Summary built) {
        Corpus corpus = data.corpus;
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("status", data.status);
        root.put("warnings", data.warnings);
        root.put("space", corpus.spaceKey);
        root.put("seed", data.config.seed);
        root.put("config", data.config);
        root.put("promptHashes", data.promptHashes);
        List<Map<String, Object>> passages = new ArrayList<>();
        for (Corpus.Passage p : corpus.passages) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", p.id().toString());
            m.put("book", corpus.bookLabel(p.bookId()));
            m.put("ordinal", p.ordinal());
            m.put("kind", p.kind());
            m.put("path", p.headingPath());
            passages.add(m);
        }
        root.put("passages", passages);
        List<Map<String, Object>> questions = new ArrayList<>();
        for (Question q : data.questions) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", q.id());
            m.put("type", q.type().letter);
            m.put("text", q.text());
            m.put("sources", q.sources().stream().map(corpus.index::get).toList());
            m.put("overlap", q.overlap());
            m.put("overlapPlain", q.overlapPlain());
            m.put("attempts", q.attempts());
            questions.add(m);
        }
        root.put("questions", questions);
        root.put("typeReports", data.reports.values().stream().map(Report.TypeRow::of).toList());
        Map<String, Object> lists = new LinkedHashMap<>();
        data.lists.forEach((variant, byQuestion) -> {
            Map<String, Object> perQuestion = new LinkedHashMap<>();
            for (Question q : data.questions) {
                List<Fusion.Ranked> ranked = byQuestion.getOrDefault(q.id(), List.of());
                perQuestion.put(q.id(), ranked.stream().map(r -> List.of(corpus.index.get(r.chunkId()), r.score())).toList());
            }
            lists.put(variant, perQuestion);
        });
        root.put("rankedLists", lists);
        root.put("judgments", judgments(data.judgments, data.questions, corpus));
        root.put("judgments2", judgments(data.judgments2, data.questions, corpus));
        root.put("fidelity", data.fidelity);
        root.put("parity", Map.of("vectorLeg", data.parityVector, "textLeg", data.parityText, "control", data.parityControl, "union", data.parityUnion,
                "v0MeanCosine", data.v0MeanCosine, "v0MinCosine", data.v0MinCosine));
        root.put("failures", data.failures);
        root.put("restriction", data.corpus.restriction);
        root.put("selectionHalf", data.selectionHalf);
        root.put("measurementHalf", data.measurementHalf);
        Map<String, Object> summary = new LinkedHashMap<>();
        eval.headline().forEach((variant, row) -> {
            Map<String, Object> metrics = new LinkedHashMap<>();
            row.forEach((metric, interval) -> metrics.put(metric.name(), List.of(interval.mean(), interval.low(), interval.high(), interval.n())));
            summary.put(variant, metrics);
        });
        root.put("summary", summary);
        if (!data.config.strictOnly) {
            Evaluation.Agreement a = eval.agreement();
            root.put("judgeAgreement", Map.of("pairs", a.pairs(), "questions", a.questions(), "kappa", a.kappa(),
                    "quadraticKappa", a.quadraticKappa(), "kappaAnswers", a.kappaAnswers(), "exact", a.exact()));
        }
        root.put("strictOnly", data.config.strictOnly);
        root.put("sourcePassages", data.sourcePassages.stream().map(p -> corpus.index.get(p.id())).toList());
        Map<String, Object> phases = new LinkedHashMap<>();
        data.ledger.snapshot().forEach((name, p) -> phases.put(name, Map.of("calls", p.calls.get(), "cached", p.cached.get(),
                "inputTokens", p.inputTokens.get(), "outputTokens", p.outputTokens.get(), "usdAll", p.usdTotal(), "usdPaidNow", p.usdPaidNow())));
        root.put("phases", phases);
        if (built != null) {
            root.put("index", built);
        }
        return Json.pretty(root);
    }

    private static Map<String, Object> judgments(Map<String, Map<UUID, Judging.Judgment>> judgments, List<Question> questions, Corpus corpus) {
        Map<String, Object> out = new LinkedHashMap<>();
        for (Question q : questions) {
            Map<UUID, Judging.Judgment> m = judgments.get(q.id());
            if (m == null) {
                continue;
            }
            Map<String, Object> perPassage = new LinkedHashMap<>();
            m.forEach((id, j) -> perPassage.put(String.valueOf(corpus.index.get(id)), List.of(j.grade(), j.rationale())));
            out.put(q.id(), perPassage);
        }
        return out;
    }
}
