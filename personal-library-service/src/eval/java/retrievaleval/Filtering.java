package retrievaleval;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Predicate;

import com.personallibrary.model.CallContext;
import com.personallibrary.model.ClassificationGateway;
import com.personallibrary.model.DecisionAnswer;
import com.personallibrary.model.DecisionCall;
import com.personallibrary.model.DecisionOutcome;
import com.personallibrary.model.DecisionPriority;
import com.personallibrary.model.PromptRepository;
import com.personallibrary.retrieval.FoundPassage;
import com.personallibrary.retrieval.PassageRetriever;
import com.personallibrary.retrieval.RetrievalResult;
import com.personallibrary.retrieval.RetrievalSettings;
import com.personallibrary.retrieval.ScopeResolution;
import com.personallibrary.retrieval.ScopeResolver;
import com.personallibrary.retrieval.SourceScope;

import tools.jackson.databind.JsonNode;

/**
 * The end-to-end retriever, measured two ways. {@link #production} runs the real {@code PassageRetriever} (hybrid
 * search, diversification, the relevance filter) with neighbour expansion off, so every result is one chunk. {@link #port}
 * applies the same selection and the same relevance decision file to the candidates of any other variant: the
 * diversification rule is a copy of production's (its class is internal), and {@link #agreement} compares the port with the
 * real retriever on the baseline, so a drift between them shows in the report.
 */
final class Filtering {

    private static final String DECISION = "answer/passage-relevance";

    private final PassageRetriever retriever;
    private final ScopeResolver resolver;
    private final ClassificationGateway classification;
    private final PromptRepository promptRepository;
    private final Corpus corpus;
    private final FileCache cache;
    private final Ledger ledger;
    private final Budget budget;
    private final EvalConfig config;
    /** Input tokens one relevance decision of a passage is assumed to use; replaced by the measured figure after the retriever phase. */
    private volatile double tokensPerDecision;
    private final java.util.concurrent.atomic.AtomicLong judgedTotal = new java.util.concurrent.atomic.AtomicLong();
    private final java.util.concurrent.ConcurrentLinkedQueue<Written> written = new java.util.concurrent.ConcurrentLinkedQueue<>();

    private record Written(String phase, String key, FileCache.Entry entry) {
    }

    /**
     * The tokens one decision is assumed to use before any is measured: the configured figure, or more when the library's
     * passages are longer (a decision carries the passage text, up to 4,000 characters).
     */
    static double assumedTokensPerDecision(Corpus corpus, EvalConfig config) {
        double average = corpus.passages.stream().mapToLong(p -> Tokens.estimate(p.text().length() > 4000 ? p.text().substring(0, 4000)
                : p.text())).average().orElse(0);
        return Math.max(config.decisionInputTokens, average + 60);
    }

    Filtering(PassageRetriever retriever, ScopeResolver resolver, ClassificationGateway classification,
            PromptRepository promptRepository, Corpus corpus, FileCache cache, Ledger ledger, Budget budget,
            EvalConfig config) {
        this.retriever = retriever;
        this.resolver = resolver;
        this.classification = classification;
        this.promptRepository = promptRepository;
        this.corpus = corpus;
        this.cache = cache;
        this.ledger = ledger;
        this.budget = budget;
        this.config = config;
        this.tokensPerDecision = assumedTokensPerDecision(corpus, config);
    }

    /** Production's own query embedding, priced at the embedding model of the library. */
    private double queryCost(String text) {
        return Tokens.estimate(text) * config.price(corpus.model).input / 1e6;
    }

    /**
     * Replaces the estimate of the retriever's decisions by what the call log measured: the figure for the next estimates,
     * and the cached results of this run restated, so a later run reports what the decisions really cost.
     */
    void restate(String phase, double measuredUsd, long measuredInputTokens) {
        long judged = judgedTotal.get();
        if (judged > 0 && measuredInputTokens > 0) {
            tokensPerDecision = measuredInputTokens / (double) judged;
        }
        double estimated = written.stream().filter(w -> w.phase().equals(phase)).mapToDouble(w -> w.entry().usd()).sum();
        if (estimated <= 0 || measuredUsd <= 0) {
            return;
        }
        for (Written w : written) {
            if (w.phase().equals(phase)) {
                FileCache.Entry e = w.entry();
                cache.put(phase, w.key(), new FileCache.Entry(e.output(), Math.round(e.inputTokens() * measuredUsd / estimated), e.outputTokens(),
                        e.usd() * measuredUsd / estimated, e.model(), e.latencyMs()));
            }
        }
    }

    private RetrievalSettings settings() {
        return new RetrievalSettings(null, null, config.limit, config.candidates, null, null, null, null, null, null, 0,
                null, null, null, null, new RetrievalSettings.Relevance(true, null, null, null, null), null, Boolean.FALSE);
    }

    private String decisionSha() {
        return promptRepository.get(DECISION).sha256();
    }

    /** The real retriever with the relevance filter on; the chunk of each returned passage, in the retriever's order. */
    List<Fusion.Ranked> production(String text) {
        String key = Json.hashOf("retriever", decisionSha(), text, Json.write(settings()));
        Optional<FileCache.Entry> hit = cache.get("filter.production", key);
        if (hit.isPresent()) {
            ledger.record("filter.production", true, hit.get().inputTokens(), hit.get().outputTokens(), hit.get().usd());
            return decode(hit.get().output());
        }
        double worst = decisionCost(Math.round(config.filterCandidates * tokensPerDecision)) + queryCost(text);
        budget.reserve(worst);
        RetrievalResult result;
        try {
            ScopeResolution resolution = resolver.resolve(corpus.sourceScope());
            result = retriever.retrieve(text, resolution, settings(), CallContext.of("eval.filter.production"));
        } catch (RuntimeException e) {
            budget.release(worst);
            throw e;
        }
        if (!result.relevance().applied() || result.relevance().unjudged() > 0) {
            budget.release(worst);
            throw new IllegalStateException("The relevance filter did not run for a query (" + result.relevance().reason()
                    + "); B0+F would be measured without it. Check the classification vendor key.");
        }
        List<Fusion.Ranked> list = new ArrayList<>();
        for (FoundPassage p : result.passages()) {
            list.add(new Fusion.Ranked(p.chunkId(), p.score()));
        }
        long judged = result.stats().judged();
        judgedTotal.addAndGet(judged);
        long tokens = Math.round(judged * tokensPerDecision);
        double usd = decisionCost(tokens) + queryCost(text);
        budget.settle(worst, usd);
        FileCache.Entry entry = new FileCache.Entry(encode(list), tokens, 0, usd, "production-retriever", 0);
        cache.put("filter.production", key, entry);
        written.add(new Written("filter.production", key, entry));
        ledger.record("filter.production", false, tokens, 0, usd);
        return list;
    }

    /**
     * Selection and relevance filter over the candidates of a variant, as the production retriever does it: the first
     * {@code candidates} of the list, diversified over the books (the evidence floor, a fraction of the best score; none when the scores are not comparable with it), the first
     * {@code filterCandidates} judged, the relevant (and unjudged) ones kept in order, at most {@code limit}.
     */
    List<Fusion.Ranked> port(String text, List<Fusion.Ranked> candidates, double evidenceFloor) {
        List<Fusion.Ranked> pool = candidates.size() > config.candidates ? candidates.subList(0, config.candidates) : candidates;
        List<Fusion.Ranked> selected = pool;
        int judgedMax = Math.max(config.limit, config.filterCandidates);
        if (corpus.books().size() > 1 && !pool.isEmpty()) {
            int perBookMin = Math.min(2, config.limit);
            int perBookMax = Math.max(Math.max(1, perBookMin), (config.limit + 1) / 2);
            int max = (int) Math.ceil(perBookMax * judgedMax / (double) config.limit);
            double threshold = pool.get(0).score() * evidenceFloor;
            boolean floor = evidenceFloor >= 0 && pool.get(0).score() > 0;
            Predicate<Fusion.Ranked> evidence = floor ? r -> r.score() >= threshold : r -> true;
            selected = select(pool, judgedMax, perBookMin, Math.max(max, perBookMin), evidence);
        } else if (selected.size() > judgedMax) {
            selected = selected.subList(0, judgedMax);
        }
        List<Fusion.Ranked> toJudge = selected.size() > judgedMax ? selected.subList(0, judgedMax) : selected;
        Map<UUID, Verdict> verdicts = judge(text, toJudge);
        List<Fusion.Ranked> kept = new ArrayList<>();
        for (Fusion.Ranked r : toJudge) {
            Verdict v = verdicts.get(r.chunkId());
            if (v == null || v.accepted()) {
                kept.add(r);
            }
        }
        return kept.size() > config.limit ? new ArrayList<>(kept.subList(0, config.limit)) : kept;
    }

    /** Which of the chunks in the rankings both lists agree on: the share of questions with the same chunks. */
    static double agreement(List<List<UUID>> a, List<List<UUID>> b) {
        int same = 0;
        for (int i = 0; i < a.size(); i++) {
            if (new HashSet<>(a.get(i)).equals(new HashSet<>(b.get(i)))) {
                same++;
            }
        }
        return a.isEmpty() ? Double.NaN : same / (double) a.size();
    }

    /** Copy of the production Diversifier: which passages are in (the order stays that of the pool). */
    static List<Fusion.Ranked> select(List<Fusion.Ranked> pool, int limit, int min, int max, Predicate<Fusion.Ranked> evidence,
            Map<UUID, UUID> bookOf) {
        Map<UUID, List<Fusion.Ranked>> byBook = new LinkedHashMap<>();
        for (Fusion.Ranked p : pool) {
            if (evidence.test(p)) {
                byBook.computeIfAbsent(bookOf.get(p.chunkId()), b -> new ArrayList<>()).add(p);
            }
        }
        Set<UUID> taken = new HashSet<>();
        Map<UUID, Integer> perBook = new HashMap<>();
        for (int round = 0; round < min && taken.size() < limit; round++) {
            for (List<Fusion.Ranked> book : byBook.values()) {
                if (taken.size() >= limit) {
                    break;
                }
                if (round < book.size()) {
                    Fusion.Ranked p = book.get(round);
                    taken.add(p.chunkId());
                    perBook.merge(bookOf.get(p.chunkId()), 1, Integer::sum);
                }
            }
        }
        for (Fusion.Ranked p : pool) {
            if (taken.size() >= limit) {
                break;
            }
            UUID book = bookOf.get(p.chunkId());
            if (taken.contains(p.chunkId()) || perBook.getOrDefault(book, 0) >= max || !evidence.test(p)) {
                continue;
            }
            taken.add(p.chunkId());
            perBook.merge(book, 1, Integer::sum);
        }
        List<Fusion.Ranked> selected = new ArrayList<>();
        for (Fusion.Ranked p : pool) {
            if (taken.contains(p.chunkId())) {
                selected.add(p);
            }
        }
        return selected;
    }

    private List<Fusion.Ranked> select(List<Fusion.Ranked> pool, int limit, int min, int max, Predicate<Fusion.Ranked> evidence) {
        Map<UUID, UUID> bookOf = new HashMap<>();
        corpus.passages.forEach(p -> bookOf.put(p.id(), p.bookId()));
        return select(pool, limit, min, max, evidence, bookOf);
    }

    private record Verdict(double probability, boolean accepted) {
    }

    /** One decision call per question over the candidates; verdicts cached per question and candidate set. */
    private Map<UUID, Verdict> judge(String question, List<Fusion.Ranked> candidates) {
        String sha = decisionSha();
        List<Corpus.Passage> passages = candidates.stream().map(r -> corpus.byId.get(r.chunkId())).toList();
        String key = Json.hashOf("decision", sha, question.strip().toLowerCase(java.util.Locale.ROOT),
                passages.stream().map(p -> p.id() + ":" + Json.sha256(p.text())).toList());
        Optional<FileCache.Entry> hit = cache.get("filter.port", key);
        if (hit.isPresent()) {
            ledger.record("filter.port", true, hit.get().inputTokens(), hit.get().outputTokens(), hit.get().usd());
            return readVerdicts(hit.get().output());
        }
        if (passages.isEmpty()) {
            return Map.of();
        }
        long estimated = Math.round(passages.size() * tokensPerDecision);
        double worst = decisionCost(estimated);
        budget.reserve(worst);
        DecisionOutcome outcome;
        try {
            List<Map<String, Object>> items = new ArrayList<>();
            for (Corpus.Passage p : passages) {
                String text = p.text().length() > 4000 ? p.text().substring(0, 4000) : p.text();
                items.add(Map.of("key", p.id().toString(), "heading", flat(p.headingPath()), "text", text));
            }
            String boundary = "b" + Json.sha256(key).substring(0, 12);
            outcome = classification.decide(DecisionCall.of(DECISION,
                    Map.of("boundary", boundary, "question", question, "passages", items),
                    CallContext.of("eval.filter.port")).withPriority(DecisionPriority.BACKGROUND));
        } catch (RuntimeException e) {
            budget.release(worst);
            throw e;
        }
        Map<UUID, Verdict> verdicts = new LinkedHashMap<>();
        for (Corpus.Passage p : passages) {
            DecisionAnswer answer = outcome.answer("relevant", p.id().toString());
            if (answer instanceof DecisionAnswer.YesNo yes) {
                verdicts.put(p.id(), new Verdict(yes.probability(), yes.accepted()));
            }
        }
        long tokens = outcome.usage() != null && outcome.usage().input() != null ? outcome.usage().input() : estimated;
        double usd = decisionCost(tokens);
        budget.settle(worst, usd);
        cache.put("filter.port", key, new FileCache.Entry(writeVerdicts(verdicts), tokens, 0, usd, String.valueOf(outcome.model()), outcome.latencyMs()));
        ledger.record("filter.port", false, tokens, 0, usd);
        return verdicts;
    }

    private double decisionCost(long inputTokens) {
        // the relevance decision runs on the classification vendor; its price is the table's entry for gpt-6-luna
        return inputTokens * config.price("gpt-6-luna").input / 1e6;
    }

    private static String flat(String text) {
        return text == null ? "" : text.replaceAll("\\s+", " ").strip();
    }

    private static String writeVerdicts(Map<UUID, Verdict> verdicts) {
        List<Map<String, Object>> rows = new ArrayList<>();
        verdicts.forEach((id, v) -> rows.add(Map.of("id", id.toString(), "p", v.probability(), "accepted", v.accepted())));
        return Json.write(rows);
    }

    private static Map<UUID, Verdict> readVerdicts(String json) {
        Map<UUID, Verdict> verdicts = new LinkedHashMap<>();
        for (JsonNode row : Json.tree(json)) {
            verdicts.put(UUID.fromString(row.get("id").asString()), new Verdict(row.get("p").asDouble(), row.get("accepted").asBoolean()));
        }
        return verdicts;
    }

    private static String encode(List<Fusion.Ranked> list) {
        List<Map<String, Object>> rows = new ArrayList<>();
        list.forEach(r -> rows.add(Map.of("id", r.chunkId().toString(), "s", r.score())));
        return Json.write(rows);
    }

    private static List<Fusion.Ranked> decode(String json) {
        List<Fusion.Ranked> list = new ArrayList<>();
        for (JsonNode row : Json.tree(json)) {
            list.add(new Fusion.Ranked(UUID.fromString(row.get("id").asString()), row.get("s").asDouble()));
        }
        return list;
    }
}
