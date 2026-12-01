package retrievaleval;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import com.personallibrary.retrieval.Passage;
import com.personallibrary.retrieval.PassageSearch;
import com.personallibrary.retrieval.RetrievalSettings;
import com.personallibrary.retrieval.SearchOptions;

/**
 * The retrieval variants. {@code B0} is the production passage search itself (hybrid vector and full text, reciprocal
 * rank fusion with k 60, over the whole library, the settings of the production retriever); the diagnostics
 * {@code B0.vec} and {@code B0.txt} are its two legs. Every other variant is built from the same pieces over the
 * evaluation's own index tables: exact cosine, production's full-text logic and RRF k 60, with another text or vectors
 * (V1, V2), a third leg of generated questions (V4) or a reranker over the first 60 (V3).
 */
final class Variants {

    static final String B0 = "B0";
    static final String B0_VECTOR = "B0.vec";
    static final String B0_TEXT = "B0.txt";
    /** The same hybrid built by the harness over the original text and vectors: a self-check of the machinery. */
    static final String CONTROL = "CTRL";
    /** The original text re-embedded through the gateway path that V1 and V2 use: the baseline of those two. */
    static final String V0 = "V0";
    /** The reranker over the harness's own hybrid: the baseline of the rerank combinations. */
    static final String CONTROL_RERANKED = "CTRL+V3";
    static final String V1 = "V1";
    static final String V2 = "V2";
    static final String V3 = "V3";
    static final String V4 = "V4";
    static final String V4_ONLY = "V4.only";
    static final List<String> BASIC = List.of(B0, B0_VECTOR, B0_TEXT, CONTROL, V0, V1, V2, V3, V4, V4_ONLY, CONTROL_RERANKED,
            "V1+V3", "V2+V3", "V4+V3", "V2+V4", "V2+V4+V3");
    /** Variants that are diagnostics of the machinery, of one leg or baselines, not candidates for production. */
    static final java.util.Set<String> DIAGNOSTIC = java.util.Set.of(B0_VECTOR, B0_TEXT, CONTROL, V0, V4_ONLY, CONTROL_RERANKED);

    /**
     * A family of paired comparisons: variants against the baseline that differs from them only by the change under test.
     * The harness's own legs are exact (a sequential scan); production's are approximate above a size (HNSW, halfvec, capped
     * counts), so a variant built from the harness's legs is compared with the harness's own baseline, never with B0.
     * Each family is corrected for multiple comparisons on its own.
     */
    record Family(String title, String baseline, List<String> variants) {
    }

    static final List<Family> FAMILIES = List.of(
            new Family("the reranker over production's candidates, against B0 (both start from production's hybrid)", B0, List.of(V3)),
            new Family("index-side changes, against CTRL (the harness's own exact hybrid over the original text and stored vectors)", CONTROL,
                    List.of(V1, V2, V4, "V2+V4")),
            new Family("index-side changes with the reranker, against CTRL+V3", CONTROL_RERANKED,
                    List.of("V1+V3", "V2+V3", "V4+V3", "V2+V4+V3")),
            new Family("prefix and context, against V0 (the original text re-embedded through the same gateway path as V1 and V2)", V0,
                    List.of(V1, V2)));

    static final String ORIGINAL = "orig";
    static final String REEMBEDDED = "v0";
    static final String PREFIXED = "v1";
    static final String CONTEXTUAL = "v2";
    static final String QUESTIONS = "v4q";
    static final int RRF_K = 60;
    /** Question rows read before they are collapsed to passages. */
    static final int QUESTION_ROWS = 400;

    /** The ranked top list of a variant for one question and what it cost in time. */
    record Result(List<Fusion.Ranked> ranked, long millis, long rerankMillis) {
    }

    /** A variant that is not built in (a planted oracle or random ranking in the tests). */
    interface Extra {
        List<Fusion.Ranked> rank(String questionId, String queryText, float[] queryVector, List<UUID> allPassages);
    }

    private final PassageSearch search;
    private final EvalIndex index;
    private final Corpus corpus;
    private final EvalConfig config;
    private final Rerank rerank;
    private final SearchOptions options;
    private final Map<String, Extra> extras = new java.util.LinkedHashMap<>();

    Variants(PassageSearch search, EvalIndex index, Corpus corpus, EvalConfig config, Rerank rerank) {
        this.search = search;
        this.index = index;
        this.corpus = corpus;
        this.config = config;
        this.rerank = rerank;
        this.options = new SearchOptions(corpus.spaceKey, config.candidates, config.candidates,
                RetrievalSettings.defaults().kinds());
    }

    Variants withExtra(String name, Extra extra) {
        extras.put(name, extra);
        return this;
    }

    List<String> names() {
        List<String> names = new ArrayList<>(BASIC);
        names.addAll(extras.keySet());
        return names;
    }

    /** All variants for one question; a base list is computed once and reused by the variants built on it. */
    Map<String, Result> runAll(String questionId, String text, float[] vector) {
        Map<String, Result> memo = new ConcurrentHashMap<>();
        Map<String, Result> ordered = new java.util.LinkedHashMap<>();
        for (String name : names()) {
            ordered.put(name, run(name, questionId, text, vector, memo));
        }
        return ordered;
    }

    private Result run(String name, String questionId, String text, float[] vector, Map<String, Result> memo) {
        Result known = memo.get(name);
        if (known != null) {
            return known;
        }
        Result result = compute(name, questionId, text, vector, memo);
        memo.put(name, result);
        return result;
    }

    private Result compute(String name, String questionId, String text, float[] vector, Map<String, Result> memo) {
        int n = config.candidates;
        long started = System.nanoTime();
        switch (name) {
            case B0: {
                List<Fusion.Ranked> list = ranked(search.hybrid(corpus.passageScope(), text, vector, options));
                return new Result(list, millis(started), 0);
            }
            case B0_VECTOR:
                return new Result(ranked(search.vector(corpus.passageScope(), vector, options)), millis(started), 0);
            case B0_TEXT:
                return new Result(ranked(search.fullText(corpus.passageScope(), text, options)), millis(started), 0);
            case CONTROL:
                return timed(started, Fusion.rrf(List.of(index.vectorLeg(ORIGINAL, vector, n), index.textLeg(ORIGINAL, text, n)),
                        RRF_K, n));
            case V0:
                return timed(started, Fusion.rrf(List.of(index.vectorLeg(REEMBEDDED, vector, n), index.textLeg(ORIGINAL, text, n)),
                        RRF_K, n));
            case V1:
                return timed(started, Fusion.rrf(List.of(index.vectorLeg(PREFIXED, vector, n), index.textLeg(ORIGINAL, text, n)),
                        RRF_K, n));
            case V2:
                return timed(started, Fusion.rrf(List.of(index.vectorLeg(CONTEXTUAL, vector, n), index.textLeg(CONTEXTUAL, text, n)),
                        RRF_K, n));
            case V4:
                return timed(started, Fusion.rrf(List.of(index.vectorLeg(ORIGINAL, vector, n), index.textLeg(ORIGINAL, text, n),
                        questionLeg(vector)), RRF_K, n));
            case V4_ONLY:
                return timed(started, questionLeg(vector));
            case "V2+V4":
                return timed(started, Fusion.rrf(List.of(index.vectorLeg(CONTEXTUAL, vector, n), index.textLeg(CONTEXTUAL, text, n),
                        questionLeg(vector)), RRF_K, n));
            case V3:
                return reranked(run(B0, questionId, text, vector, memo), text);
            case CONTROL_RERANKED:
                return reranked(run(CONTROL, questionId, text, vector, memo), text);
            case "V1+V3":
                return reranked(run(V1, questionId, text, vector, memo), text);
            case "V2+V3":
                return reranked(run(V2, questionId, text, vector, memo), text);
            case "V4+V3":
                return reranked(run(V4, questionId, text, vector, memo), text);
            case "V2+V4+V3":
                return reranked(run("V2+V4", questionId, text, vector, memo), text);
            default: {
                Extra extra = extras.get(name);
                if (extra == null) {
                    throw new IllegalArgumentException("Unknown variant " + name);
                }
                return new Result(extra.rank(questionId, text, vector, corpus.passages.stream().map(Corpus.Passage::id).toList()),
                        0, 0);
            }
        }
    }

    private List<Fusion.Ranked> questionLeg(float[] vector) {
        return Fusion.maxPerPassage(index.questionHits(QUESTIONS, vector, QUESTION_ROWS), config.candidates);
    }

    /** Reranks the first {@code rerankCandidates} of a base list; the rest is dropped (the list has that many). */
    Result reranked(Result base, String queryText) {
        List<Fusion.Ranked> top = base.ranked().size() > config.rerankCandidates
                ? base.ranked().subList(0, config.rerankCandidates) : base.ranked();
        for (Fusion.Ranked r : top) {
            if (corpus.byId.get(r.chunkId()) == null) {
                throw new IllegalStateException("The list of a variant holds passage " + r.chunkId() + " that is not in the evaluated corpus: "
                        + "the index changed since the corpus was loaded, or a scope returned a passage outside it. Reload the corpus and run again.");
            }
        }
        List<String> docs = top.stream().map(r -> corpus.byId.get(r.chunkId()).text()).toList();
        Rerank.Scores scores = rerank.scores("rerank", queryText, docs);
        List<Integer> order = new ArrayList<>();
        for (int i = 0; i < top.size(); i++) {
            order.add(i);
        }
        order.sort((a, b) -> {
            int c = Double.compare(scores.scores()[b], scores.scores()[a]);
            return c != 0 ? c : Integer.compare(a, b);
        });
        List<Fusion.Ranked> result = new ArrayList<>();
        for (int i : order) {
            result.add(new Fusion.Ranked(top.get(i).chunkId(), scores.scores()[i]));
        }
        return new Result(result, base.millis(), scores.callMillis());
    }

    private static Result timed(long started, List<Fusion.Ranked> list) {
        return new Result(list, millis(started), 0);
    }

    private static long millis(long started) {
        return (System.nanoTime() - started) / 1_000_000;
    }

    /** The harness's own two legs over the original index, for the parity check against production's legs. */
    List<List<Fusion.Ranked>> ownLegs(String text, float[] vector) {
        return List.of(index.vectorLeg(ORIGINAL, vector, config.candidates), index.textLeg(ORIGINAL, text, config.candidates));
    }

    static List<Fusion.Ranked> ranked(List<Passage> passages) {
        List<Fusion.Ranked> list = new ArrayList<>();
        for (Passage p : passages) {
            list.add(new Fusion.Ranked(p.chunkId(), p.score()));
        }
        return list;
    }

    static Map<String, Integer> emptyCounts() {
        return new HashMap<>();
    }
}
