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
 * The retrieval variants. {@code B0} is the production passage search itself (the candidate pool: the best 40 of the vector
 * leg and the best 20 of the full-text leg, each once, ordered by cosine similarity to the query; over the whole library,
 * the settings of the production retriever); the diagnostics {@code B0.vec} and {@code B0.txt} are its two legs.
 * {@code B0.rrf} is the production search before recommendation R2 was adopted, kept so that past reports stay
 * reproducible: equal-weight reciprocal rank fusion (k 60) of the two legs of 60 passages each; the reports before R2b
 * call it B0. Every other variant is built from the same pieces over the evaluation's own index tables: exact cosine,
 * production's full-text logic and RRF k 60, with another text or vectors (V1, V2), a third leg of generated questions
 * (V4) or a reranker over the first 60 (V3, which reranks B0; {@code B0.rrf+V3} is the reranker over the old fusion).
 * <p>
 * The {@code R2.*} variants are the fusion options of recommendation R2, all built from the harness's own two legs over the
 * original index: weighted reciprocal rank fusion ({@code R2.w2}, {@code R2.w3}, {@code R2.w5}: the vector leg weighs 2, 3 or 5
 * against 1), query-shape weighting ({@code R2.shape}) and the full-text leg only adding candidates ({@code R2.union}); the
 * vector leg alone is {@code B0.vec}. Every one of them, and every other variant {@code X}, has a reranked twin {@code X+V3}
 * that reranks the first {@code rerankCandidates} of X's own list.
 */
final class Variants {

    static final String B0 = "B0";
    static final String B0_VECTOR = "B0.vec";
    static final String B0_TEXT = "B0.txt";
    /** Production's search before R2: equal-weight RRF of its two legs of {@code candidates} passages, built from B0.vec and B0.txt. */
    static final String B0_RRF = "B0.rrf";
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
    static final String RERANKED = "+V3";
    static final String SHAPE = "R2.shape";
    static final String UNION = "R2.union";
    /** Computed whatever the selection: the parity checks and every comparison of the report read them. */
    static final List<String> REQUIRED = List.of(B0, B0_VECTOR, B0_TEXT, B0_RRF, CONTROL, UNION);
    /** The baselines the R2 variants are compared with, next to what the parity checks need. */
    static final List<String> R2_BASE = List.of(B0, B0_VECTOR, B0_TEXT, B0_RRF, CONTROL, V3, B0_RRF + RERANKED);
    /** The variants of the first evaluation that are reranked: each of them costs its own reranker calls. */
    static final List<String> BASIC_RERANKED = List.of(V3, CONTROL_RERANKED, "V1+V3", "V2+V3", "V4+V3", "V2+V4+V3");
    static final List<String> BASIC = List.of(B0, B0_VECTOR, B0_TEXT, B0_RRF, CONTROL, V0, V1, V2, V3, V4, V4_ONLY, CONTROL_RERANKED,
            "V1+V3", "V2+V3", "V4+V3", "V2+V4", "V2+V4+V3");
    /** Variants that are diagnostics of the machinery, of one leg or baselines, not candidates for production. */
    static final java.util.Set<String> DIAGNOSTIC = java.util.Set.of(B0_VECTOR, B0_TEXT, B0_RRF, CONTROL, V0, V4_ONLY, CONTROL_RERANKED);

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

    /** The unreranked fusion options of R2: the vector leg alone, the weighted fusions as the config says, the shape rule, the union. */
    static List<String> r2Plain(EvalConfig config) {
        List<String> names = new ArrayList<>();
        names.add(B0_VECTOR);
        for (double w : config.fusionVectorWeights) {
            names.add(weightedName(w));
        }
        names.add(SHAPE);
        names.add(UNION);
        return names;
    }

    /** Every variant R2 adds to those of the first evaluation: the options (B0.vec is already one of those) and their reranked twins. */
    static List<String> r2New(EvalConfig config) {
        List<String> names = new ArrayList<>();
        names.add(B0_RRF + RERANKED); // the reranker over the old fusion: the baseline of the reranked options
        for (String plain : r2Plain(config)) {
            if (!plain.equals(B0_VECTOR)) {
                names.add(plain);
            }
            names.add(plain + RERANKED);
        }
        return names;
    }

    static String weightedName(double vectorWeight) {
        return "R2.w" + (vectorWeight == Math.rint(vectorWeight) ? String.valueOf((long) vectorWeight) : String.valueOf(vectorWeight));
    }

    /** The R2 families: the options against B0, and each reranked option against B0+V3 (which is {@code V3}). */
    static List<Family> r2Families(EvalConfig config) {
        List<String> plain = r2Plain(config);
        return List.of(
                new Family("R2 fusion options without the reranker, against B0.rrf (production's equal-weight fusion before R2)", B0_RRF, plain),
                new Family("R2 fusion options with the reranker, against B0.rrf+V3 (the reranker over production's fusion before R2)",
                        B0_RRF + RERANKED, plain.stream().map(n -> n + RERANKED).toList()));
    }

    /** The variants a run computes: the built-in ones and the extras, cut by {@code config.variants}; in report order. */
    static List<String> select(EvalConfig config, java.util.Collection<String> extras) {
        List<String> all = new ArrayList<>(BASIC);
        all.addAll(r2New(config));
        all.addAll(extras);
        List<String> requested = config.variants;
        if (requested == null || requested.isEmpty()) {
            return all;
        }
        java.util.Set<String> wanted = new java.util.LinkedHashSet<>(REQUIRED);
        for (String entry : requested) {
            String name = entry.strip();
            switch (name.toLowerCase(java.util.Locale.ROOT)) {
                case "all" -> wanted.addAll(all);
                case "basic" -> wanted.addAll(BASIC);
                case "r2" -> {
                    wanted.addAll(R2_BASE);
                    wanted.addAll(r2Plain(config));
                    wanted.addAll(r2New(config));
                }
                default -> {
                    if (!all.contains(name)) {
                        throw new IllegalArgumentException("Unknown variant '" + name + "'; known: all, basic, r2, " + String.join(", ", all));
                    }
                    wanted.add(name);
                }
            }
        }
        return all.stream().filter(wanted::contains).toList();
    }

    /**
     * The evidence floor the production retriever applies to a list's scores (a fraction of the best score), or a negative
     * number when the scores are not comparable with it: the cosine similarities of B0, B0.vec and R2.union (production's
     * default {@code perBookFloor}), the reciprocal rank fusion scores of the other plain variants (the floor of 0.3 that
     * production applied to them before R2), none for reranked lists.
     */
    static double evidenceFloor(String variant) {
        if (variant.contains("V3") || variant.contains("+F")) {
            return -1;
        }
        if (variant.equals(B0) || variant.equals(B0_VECTOR) || variant.equals(UNION)) {
            return RetrievalSettings.defaults().perBookFloor();
        }
        return 0.3;
    }

    /** The variant whose first {@code rerankCandidates} a variant named {@code X+V3} reranks (V3 itself: B0); null if it is not reranked. */
    static String rerankedBase(String name) {
        if (name.equals(V3)) {
            return B0;
        }
        return name.endsWith(RERANKED) ? name.substring(0, name.length() - RERANKED.length()) : null;
    }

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

    /** The variants of this run, in report order. */
    List<String> names() {
        return select(config, extras.keySet());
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

    /** One variant for one question on its own (the tests compute single variants). */
    Result runOne(String name, String questionId, String text, float[] vector) {
        return run(name, questionId, text, vector, new ConcurrentHashMap<>());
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
            case B0_RRF:
                // production's former hybrid: the two legs of `candidates` passages, fused with equal weights
                return timed(started, Fusion.rrf(List.of(run(B0_VECTOR, questionId, text, vector, memo).ranked(),
                        run(B0_TEXT, questionId, text, vector, memo).ranked()), RRF_K, n));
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
            case "#vec": // every passage of the library by the vector leg's own order (the similarity of any passage to the query)
                return timed(started, index.vectorLeg(ORIGINAL, vector, corpus.passages.size()));
            case "#txt":
                return timed(started, index.textLeg(ORIGINAL, text, n));
            case SHAPE:
                return fusedByShape(started, run("#vec", questionId, text, vector, memo), run("#txt", questionId, text, vector, memo), text);
            case UNION:
                return union(started, run("#vec", questionId, text, vector, memo), run("#txt", questionId, text, vector, memo));
            default: {
                Double weight = weightOf(name);
                if (weight != null) {
                    return weighted(started, run("#vec", questionId, text, vector, memo), run("#txt", questionId, text, vector, memo),
                            weight, 1);
                }
                String base = rerankedBase(name);
                if (base != null && !extras.containsKey(name)) {
                    // every X+V3 reranks the list of its own X, never another variant's
                    return reranked(run(base, questionId, text, vector, memo), text);
                }
                Extra extra = extras.get(name);
                if (extra == null) {
                    throw new IllegalArgumentException("Unknown variant " + name);
                }
                return new Result(extra.rank(questionId, text, vector, corpus.passages.stream().map(Corpus.Passage::id).toList()),
                        0, 0);
            }
        }
    }

    /** The vector weight of a weighted variant's name ({@code R2.w3}: 3), or null for any other name. */
    private Double weightOf(String name) {
        for (double w : config.fusionVectorWeights) {
            if (weightedName(w).equals(name)) {
                return w;
            }
        }
        return null;
    }

    /**
     * Weighted reciprocal rank fusion of the harness's legs, the top {@code candidates}: a passage scores
     * {@code wVector / (60 + vector rank) + wText / (60 + text rank)}. With weights 1 and 1 this is CTRL, and so B0.
     */
    private Result weighted(long started, Result vector, Result text, double vectorWeight, double textWeight) {
        List<Fusion.Ranked> vectorTop = vector.ranked().subList(0, Math.min(config.candidates, vector.ranked().size()));
        return timed(started, Fusion.rrf(List.of(vectorTop, text.ranked()), new double[] {vectorWeight, textWeight}, RRF_K, config.candidates));
    }

    /**
     * Query-shape weighting. A query is keyword-like when it has at most {@code shapeKeywordMaxTerms} (4) distinct words, as the
     * full-text leg cuts them, and no question mark: the full-text leg is weighted high (vector 1, text 3). Any other query is a
     * natural-language question: the vector leg is weighted high (vector 3, text 1).
     */
    private Result fusedByShape(long started, Result vector, Result text, String queryText) {
        return isKeywordLike(queryText, config.shapeKeywordMaxTerms)
                ? weighted(started, vector, text, config.shapeKeywordVectorWeight, config.shapeKeywordTextWeight)
                : weighted(started, vector, text, config.shapeQuestionVectorWeight, config.shapeQuestionTextWeight);
    }

    static boolean isKeywordLike(String queryText, int maxTerms) {
        int terms = EvalIndex.terms(queryText).size();
        return !queryText.contains("?") && terms > 0 && terms <= maxTerms;
    }

    /**
     * The full-text leg only adds candidates. The pool is the first {@code unionVectorK} of the vector leg and the first
     * {@code unionTextK} of the full-text leg (a passage in both counts once). It is ordered by the vector similarity of each
     * member, the exact cosine to the query, also for a passage that only the full-text leg found; ties keep the library
     * order of the vector leg. The first {@code rerankCandidates} are kept (with 40 and 20 the pool has at most 60).
     */
    private Result union(long started, Result vectorAll, Result text) {
        java.util.Set<UUID> pool = new java.util.HashSet<>();
        vectorAll.ranked().stream().limit(config.unionVectorK).forEach(r -> pool.add(r.chunkId()));
        text.ranked().stream().limit(config.unionTextK).forEach(r -> pool.add(r.chunkId()));
        List<Fusion.Ranked> list = new ArrayList<>();
        for (Fusion.Ranked r : vectorAll.ranked()) {
            if (pool.contains(r.chunkId())) {
                list.add(r);
            }
        }
        return timed(started, list.size() > config.rerankCandidates ? new ArrayList<>(list.subList(0, config.rerankCandidates)) : list);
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
