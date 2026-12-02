package com.personallibrary.retrieval.internal;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Predicate;

import com.personallibrary.catalog.CatalogSearch;
import com.personallibrary.model.CallContext;
import com.personallibrary.model.EmbeddingGateway;
import com.personallibrary.model.TraceContext;
import com.personallibrary.processing.EmbeddingSpace;
import com.personallibrary.processing.EmbeddingSpaces;
import com.personallibrary.processing.SectionService;
import com.personallibrary.processing.SectionTree.Kind;
import com.personallibrary.processing.SectionTree.Section;
import com.personallibrary.retrieval.FoundPassage;
import com.personallibrary.retrieval.FoundPassage.BookRef;
import com.personallibrary.retrieval.FoundPassage.Gap;
import com.personallibrary.retrieval.FoundPassage.Place;
import com.personallibrary.retrieval.FoundPassage.Step;
import com.personallibrary.retrieval.Passage;
import com.personallibrary.retrieval.PassageRetriever;
import com.personallibrary.retrieval.PassageScope;
import com.personallibrary.retrieval.PassageSearch;
import com.personallibrary.retrieval.RetrievalResult;
import com.personallibrary.retrieval.RetrievalResult.Dropped;
import com.personallibrary.retrieval.RetrievalResult.MissingBook;
import com.personallibrary.retrieval.RetrievalResult.Note;
import com.personallibrary.retrieval.RetrievalResult.Outcome;
import com.personallibrary.retrieval.RetrievalResult.RelevanceReport;
import com.personallibrary.retrieval.RetrievalResult.RerankReport;
import com.personallibrary.retrieval.RetrievalResult.Stats;
import com.personallibrary.retrieval.RetrievalSettings;
import com.personallibrary.retrieval.RetrievalSettings.SearchMode;
import com.personallibrary.retrieval.ScopeResolution;
import com.personallibrary.retrieval.ScopeResolver;
import com.personallibrary.retrieval.SearchOptions;
import com.personallibrary.shared.ApiException;
import com.personallibrary.shared.BookId;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import com.personallibrary.shared.SafeText;

/** See {@link PassageRetriever}; the stages and their rules are in {@code documentation/retrieval/passage-retrieval.md}. */
@Service
class DefaultPassageRetriever implements PassageRetriever {

    private static final Logger log = LoggerFactory.getLogger(DefaultPassageRetriever.class);
    private static final String HEADING_SEPARATOR = " › ";
    private static final Set<Kind> CHAPTER_KINDS = EnumSet.of(Kind.CHAPTER, Kind.APPENDIX);

    private final java.util.concurrent.ExecutorService legExecutor = java.util.concurrent.Executors
            .newVirtualThreadPerTaskExecutor();
    private final ScopeResolver resolver;
    private final PassageSearch search;
    private final EmbeddingSpaces spaces;
    private final EmbeddingGateway embeddings;
    private final NeighbourExpander expander;
    private final RelevanceFilter relevance;
    private final CatalogSearch catalog;
    private final SectionService sections;
    private final PassageReranker reranker;
    private final PoolProperties pool;

    DefaultPassageRetriever(ScopeResolver resolver, PassageSearch search, EmbeddingSpaces spaces,
            EmbeddingGateway embeddings, NeighbourExpander expander, RelevanceFilter relevance, CatalogSearch catalog,
            SectionService sections, PassageReranker reranker, PoolProperties pool) {
        this.pool = pool;
        this.resolver = resolver;
        this.search = search;
        this.spaces = spaces;
        this.embeddings = embeddings;
        this.expander = expander;
        this.relevance = relevance;
        this.catalog = catalog;
        this.sections = sections;
        this.reranker = reranker;
    }

    @jakarta.annotation.PreDestroy
    void close() {
        legExecutor.shutdown();
    }

    @Override
    public RetrievalResult retrieve(Request request) {
        checkQuery(request.query());
        long started = System.nanoTime();
        ScopeResolution resolution = resolver.resolve(request.scope());
        long resolveMs = ms(started);
        return run(request.query(), resolution, request.settings(), request.context(), resolveMs);
    }

    @Override
    public RetrievalResult retrieve(String query, ScopeResolution resolution, RetrievalSettings settings,
            CallContext context) {
        checkQuery(query);
        return run(query, resolution, settings == null ? RetrievalSettings.defaults() : settings, context, 0);
    }

    @Override
    public List<FoundPassage> readChunks(ScopeResolution resolution, List<UUID> chunkIds) {
        return described(search.chunks(scopeOf(resolution), chunkIds));
    }

    @Override
    public List<FoundPassage> readSpan(ScopeResolution resolution, UUID bookId, long charStart, long charEnd, int offset,
            int limit) {
        return described(search.span(scopeOf(resolution), bookId, charStart, charEnd, offset, limit));
    }

    private static PassageScope scopeOf(ScopeResolution resolution) {
        if (!resolution.usable()) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "SCOPE_UNUSABLE", resolution.problem() == null
                    ? "The scope cannot be used" : resolution.problem().message());
        }
        return resolution.passageScope();
    }

    /** Every passage on its own (nothing is ranked or merged), with its citation data. */
    private List<FoundPassage> described(List<Passage> found) {
        List<NeighbourExpander.Group> groups = new ArrayList<>();
        for (int i = 0; i < found.size(); i++) {
            groups.add(new NeighbourExpander.Group(List.of(found.get(i)), found.get(i), i, 1));
        }
        return groups.isEmpty() ? List.of()
                : describe(groups, new Legs(List.of(), Map.of(), Map.of(), 0, 0), Map.of());
    }

    private static void checkQuery(String query) {
        if (query == null || query.isBlank()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "QUERY_EMPTY", "The question is empty");
        }
        if (query.length() > MAX_ACCEPTED_QUERY_CHARS) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "QUERY_TOO_LONG",
                    "The question has more than " + MAX_ACCEPTED_QUERY_CHARS + " characters");
        }
    }

    private RetrievalResult run(String rawQuery, ScopeResolution resolution, RetrievalSettings settings,
            CallContext context, long resolveMs) {
        long started = System.nanoTime() - resolveMs * 1_000_000L;
        List<Note> notes = new ArrayList<>();
        String query = rawQuery.strip();
        if (query.length() > MAX_QUERY_CHARS) {
            query = SafeText.cut(query, MAX_QUERY_CHARS);
            notes.add(Note.QUERY_TRUNCATED);
        }
        UUID trace = context != null && context.traceId() != null ? context.traceId()
                : (TraceContext.current() != null ? TraceContext.current() : TraceContext.newTraceId());
        CallContext base = context != null ? context : CallContext.of("SEARCH");
        base = new CallContext(trace, base.purpose(), base.bookId(), base.conversationId(), base.messageId(),
                base.parentCallId());
        if (!resolution.usable()) {
            return new RetrievalResult(Outcome.SCOPE_UNUSABLE, query, resolution, settings.effective(), List.of(),
                    List.of(), List.of(), settings.relevance().enabled()
                            ? new RelevanceReport(true, false, "the scope cannot be used", 0)
                            : RelevanceReport.off(),
                    RerankReport.off(), new Stats(trace, 0, 0, 0, 0, 0, 0, null, null, List.of(), null, resolveMs, 0, 0, 0, 0,
                            ms(started)), notes);
        }
        if (resolution.excludedCount() > 0) {
            notes.add(Note.BOOKS_EXCLUDED);
        }
        Set<Kind> kinds = EnumSet.copyOf(settings.kinds());
        if (resolution.section() != null && resolution.section().kind() == Kind.BIBLIOGRAPHY) {
            kinds.add(Kind.BIBLIOGRAPHY);
            notes.add(Note.BIBLIOGRAPHY_INCLUDED_BY_SCOPE);
        }
        if (resolution.section() != null && resolution.section().kind() == Kind.PUBLISHER_MATTER) {
            kinds.add(Kind.PUBLISHER_MATTER);
            notes.add(Note.PUBLISHER_MATTER_INCLUDED_BY_SCOPE);
        }
        EmbeddingSpace space = spaces.find(resolution.spaceKey()).orElseThrow();
        SearchOptions options = new SearchOptions(space.key(), settings.candidates(), settings.candidates(), kinds);
        PassageScope scope = resolution.passageScope();
        SearchMode mode = settings.mode();

        // embed the query
        long t = System.nanoTime();
        float[] vector = null;
        UUID embeddingCall = null;
        Integer embeddingTokens = null;
        if (mode != SearchMode.FULL_TEXT) {
            EmbeddingGateway.Result embedded = embeddings.embed(new EmbeddingGateway.Call(space.vendor(),
                    space.model(), List.of(query), EmbeddingGateway.Purpose.QUERY, purpose(base, "SEARCH_QUERY")));
            vector = embedded.vectors().get(0);
            embeddingCall = embedded.callId();
            embeddingTokens = embedded.usage() == null ? null : embedded.usage().input();
        }
        long embedMs = ms(t);

        // the legs and the candidate pool: the best passages of the whole scope of each leg, by similarity to the query
        t = System.nanoTime();
        Legs legs = legs(scope, query, vector, options, mode);
        // the reranker orders the best candidates of the pool by relevance; its scores replace the similarities
        PassageReranker.Outcome reranked = reranker.rerank(query, legs.pool(), settings, base);
        List<Passage> pool = reranked.pool();
        // what counts as evidence is decided on the cosine similarity of the pool, before the reranker; the reranker
        // changes the order, not which passages of a book are evidence, so the same books qualify when it is off or fails
        Set<UUID> evidenceIds = new HashSet<>();
        legs.pool().stream().filter(evidence(legs.pool(), mode, settings.perBookFloor()))
                .forEach(p -> evidenceIds.add(p.chunkId()));
        if (reranked.report().requested() && !reranked.report().applied()) {
            notes.add(Note.RERANKER_UNAVAILABLE);
        }
        int judgedMax = settings.relevance().candidates(settings.limit());
        int selectionSize = settings.relevance().enabled() ? judgedMax : settings.limit();
        List<Passage> selected;
        if (resolution.bookCount() > 1 && settings.diversify() && !pool.isEmpty()) {
            int max = (int) Math.ceil(settings.effectivePerBookMax() * selectionSize / (double) settings.limit());
            selected = Diversifier.select(pool, selectionSize, settings.perBookMin(),
                    Math.max(max, settings.perBookMin()), p -> evidenceIds.contains(p.chunkId()));
        } else {
            selected = pool.size() > selectionSize ? pool.subList(0, selectionSize) : pool;
        }
        long searchMs = ms(t);

        // the relevance filter
        t = System.nanoTime();
        List<Passage> hits = selected;
        List<Dropped> dropped = new ArrayList<>();
        Map<UUID, FoundPassage.RelevanceVerdict> verdicts = new HashMap<>();
        int judged = 0;
        int memoised = 0;
        List<UUID> decisionCalls = List.of();
        String relevanceModel = null;
        RelevanceReport report = RelevanceReport.off();
        if (settings.relevance().enabled() && !selected.isEmpty()) {
            List<Passage> candidates = selected.size() > judgedMax ? selected.subList(0, judgedMax) : selected;
            if (candidates.size() < selected.size()) {
                notes.add(Note.RELEVANCE_CANDIDATES_BOUNDED);
            }
            RelevanceFilter.Judgement judgement = relevance.judge(query, candidates, settings.relevance(),
                    purpose(base, "SEARCH_RELEVANCE"));
            judged = judgement.judged();
            memoised = judgement.memoised();
            decisionCalls = judgement.callIds();
            relevanceModel = judgement.model();
            if (judgement.failure() != null) {
                // The filter could not run: the search is not lost after the paid embedding, it is returned unfiltered
                // and says so.
                report = new RelevanceReport(true, false, judgement.failure(), candidates.size());
                notes.add(Note.RELEVANCE_UNAVAILABLE);
                hits = candidates.size() > settings.limit() ? candidates.subList(0, settings.limit()) : candidates;
            } else {
                Map<UUID, RelevanceFilter.Verdict> byChunk = new HashMap<>();
                judgement.verdicts().forEach(v -> byChunk.put(v.chunkId(), v));
                // relevant, or not judged (kept, flagged)
                Set<UUID> keep = new LinkedHashSet<>();
                candidates.forEach(p -> {
                    RelevanceFilter.Verdict v = byChunk.get(p.chunkId());
                    if (v.relevant() || !v.judged()) {
                        keep.add(p.chunkId());
                    }
                });
                Set<UUID> keptAnyway = new HashSet<>();
                if (keep.size() < settings.relevance().minKept()) {
                    candidates.stream().filter(p -> !keep.contains(p.chunkId()))
                            .sorted(Comparator.comparingDouble((Passage p) -> byChunk.get(p.chunkId()).probability())
                                    .reversed())
                            .limit(settings.relevance().minKept() - keep.size())
                            .forEach(p -> keptAnyway.add(p.chunkId()));
                }
                hits = new ArrayList<>();
                int unjudged = 0;
                String firstReason = null;
                for (Passage p : candidates) {
                    RelevanceFilter.Verdict v = byChunk.get(p.chunkId());
                    boolean kept = keep.contains(p.chunkId());
                    boolean anyway = keptAnyway.contains(p.chunkId());
                    if (kept || anyway) {
                        if (!v.judged()) {
                            unjudged++;
                            firstReason = firstReason == null ? v.notJudged() : firstReason;
                        }
                        if (hits.size() < settings.limit()) {
                            hits.add(p);
                            verdicts.put(p.chunkId(), v.judged()
                                    ? new FoundPassage.RelevanceVerdict(v.probability(), anyway
                                            ? FoundPassage.RelevanceVerdict.Status.KEPT_ANYWAY
                                            : FoundPassage.RelevanceVerdict.Status.RELEVANT, null)
                                    : new FoundPassage.RelevanceVerdict(null,
                                            FoundPassage.RelevanceVerdict.Status.NOT_JUDGED, v.notJudged()));
                        }
                    } else {
                        dropped.add(new Dropped(p.chunkId(), p.bookId(), null, p.headingPath(), excerpt(p.text()),
                                v.probability()));
                    }
                }
                if (unjudged > 0) {
                    notes.add(Note.RELEVANCE_PARTLY_UNJUDGED);
                }
                report = new RelevanceReport(true, true, firstReason, unjudged);
            }
        } else if (settings.relevance().enabled()) {
            report = new RelevanceReport(true, true, null, 0);
        }
        if (hits.size() > settings.limit()) {
            hits = hits.subList(0, settings.limit());
        }
        long filterMs = ms(t);

        // neighbours, merging and the citation data; the rank follows the position of the best chunk of each passage in
        // the list (not its score: passages the reranker scored and passages beyond its candidates are on different scales)
        t = System.nanoTime();
        List<NeighbourExpander.Group> groups = new ArrayList<>(expander.expand(hits, settings.neighbours(),
                settings.maxMergedChunks(), kinds));
        groups.sort(Comparator.comparingInt(NeighbourExpander.Group::rank));
        List<FoundPassage> found = describe(groups, legs, verdicts);
        Map<UUID, String> titles = new HashMap<>();
        resolution.books().forEach(b -> titles.put(b.bookId(), b.title()));
        found.forEach(f -> titles.put(f.book().id(), f.book().title()));
        List<Dropped> namedDrops = new ArrayList<>();
        for (Dropped d : dropped) {
            namedDrops.add(new Dropped(d.chunkId(), d.bookId(), titleOf(d.bookId(), titles), d.headingPath(),
                    d.excerpt(), d.probability()));
        }
        // books of the scope that contribute nothing: "no relevant passage found in <book>"
        List<MissingBook> missing = new ArrayList<>();
        int missingCount = 0;
        if (resolution.bookCount() > 1) {
            Set<UUID> present = new HashSet<>();
            found.forEach(f -> present.add(f.book().id()));
            for (UUID id : resolution.bookIds()) {
                if (!present.contains(id)) {
                    missingCount++;
                    if (missing.size() < RetrievalResult.MAX_MISSING_LISTED) {
                        missing.add(new MissingBook(id, titleOf(id, titles)));
                    }
                }
            }
            if (missingCount > 0) {
                notes.add(Note.NO_RELEVANT_PASSAGE_IN_BOOKS);
            }
        }
        long expandMs = ms(t);

        if (mode != SearchMode.VECTOR && distinctWords(query) > 32) {
            notes.add(Note.FULL_TEXT_TERMS_LIMITED);
        }
        Stats stats = new Stats(trace, legs.vectorCount(), legs.textCount(), legs.pool().size(), judged, memoised,
                missingCount, embeddingCall, embeddingTokens, decisionCalls, relevanceModel, resolveMs, embedMs,
                searchMs, filterMs, expandMs, ms(started));
        return new RetrievalResult(found.isEmpty() ? Outcome.NO_MATCHES : Outcome.FOUND, query, resolution,
                settings.effective(), found, namedDrops, missing, report, reranked.report(), stats, notes);
    }

    /**
     * The evidence floor of the guaranteed per-book places: a passage qualifies when its cosine similarity to the query is
     * at least {@code floor} times the best similarity of the pool; a book none of whose passages qualifies has nothing
     * relevant to say and gets no guaranteed place. The default floor is 0.05 (measured on the 476 questions of the
     * evaluation: it keeps about 98 % of the passages and of the books of a pool, as the floor of 0.3 on the fused
     * score did before the pool changed; see {@code passage-retrieval.md}). The floor never rests on the reranker's
     * score, so a book qualifies in the same way when the reranker is off or fails. Without a positive best similarity,
     * and in the single-leg modes (whose pool is already the best of the whole scope), every passage qualifies.
     */
    static Predicate<Passage> evidence(List<Passage> pool, SearchMode mode, double floor) {
        if (mode != SearchMode.HYBRID || pool.isEmpty() || pool.get(0).score() <= 0) {
            return p -> true;
        }
        double threshold = pool.get(0).score() * floor;
        return p -> p.score() >= threshold;
    }

    // ----- legs

    /** @param vectorScores the cosine similarity of every passage of the pool, those only the full-text leg found included */
    private record Legs(List<Passage> pool, Map<UUID, Double> vectorScores, Map<UUID, Double> textScores,
            int vectorCount, int textCount) {
    }

    /**
     * The hybrid pool is {@link UnionPool}: the legs get their share of the pool ({@link PoolProperties}) and run at the
     * same time; the similarity of the passages only the full-text leg found is read in one statement afterwards. A
     * single-leg search is that leg's best {@code candidates}.
     */
    private Legs legs(PassageScope scope, String query, float[] vector, SearchOptions options, SearchMode mode) {
        int size = options.candidates();
        SearchOptions vectorOptions = options.withLimit(mode == SearchMode.HYBRID ? pool.vectorShare(size) : size);
        SearchOptions textOptions = options.withLimit(mode == SearchMode.HYBRID ? pool.textShare(size) : size);
        // the two legs read the same tables and need each other for nothing: they run at the same time
        java.util.concurrent.CompletableFuture<List<Passage>> vectorFuture = mode == SearchMode.FULL_TEXT ? null
                : java.util.concurrent.CompletableFuture.supplyAsync(() -> search.vector(scope, vector, vectorOptions),
                        legExecutor);
        List<Passage> textHits = mode == SearchMode.VECTOR ? List.of() : search.fullText(scope, query, textOptions);
        List<Passage> vectorHits;
        try {
            vectorHits = vectorFuture == null ? List.of() : vectorFuture.join();
        } catch (java.util.concurrent.CompletionException e) {
            if (e.getCause() instanceof RuntimeException runtime) {
                throw runtime;
            }
            throw e;
        }
        Map<UUID, Double> vectorScores = new HashMap<>();
        Map<UUID, Double> textScores = new HashMap<>();
        vectorHits.forEach(p -> vectorScores.put(p.chunkId(), p.score()));
        textHits.forEach(p -> textScores.put(p.chunkId(), p.score()));
        List<Passage> candidates = switch (mode) {
            case HYBRID -> {
                Map<UUID, Double> similarity = search.similarities(vector, options,
                        JdbcPassageSearch.textOnly(vectorHits, textHits));
                long missing = textHits.stream().filter(p -> !vectorScores.containsKey(p.chunkId()) && !similarity.containsKey(p.chunkId())).count();
                if (missing > 0) {
                    // a chunk lost its vector while the search ran (the book is being re-embedded): it stays in the pool, last
                    log.warn("{} passages of the full-text leg have no vector in the space; they are placed after the others", missing);
                }
                vectorScores.putAll(similarity);
                yield UnionPool.merge(vectorHits, textHits, similarity, size);
            }
            case VECTOR -> vectorHits;
            case FULL_TEXT -> textHits;
        };
        return new Legs(candidates, vectorScores, textScores, vectorHits.size(), textHits.size());
    }

    // ----- the citation data

    /**
     * What a citation says about each passage. Every lookup is one statement for all passages together (the books, the
     * paths of their sections), so a result of ten passages from ten books costs the same as one from a single book.
     */
    private List<FoundPassage> describe(List<NeighbourExpander.Group> groups, Legs legs,
            Map<UUID, FoundPassage.RelevanceVerdict> verdicts) {
        Set<UUID> bookIds = new LinkedHashSet<>();
        Set<UUID> sectionIds = new LinkedHashSet<>();
        groups.forEach(g -> {
            bookIds.add(g.first().bookId());
            sectionIds.add(g.best().sectionId());
        });
        Map<UUID, CatalogSearch.BookCitation> citations = catalog.citations(bookIds);
        Map<UUID, List<Section>> paths = sections.paths(sectionIds);
        List<FoundPassage> result = new ArrayList<>();
        int rank = 1;
        for (NeighbourExpander.Group g : groups) {
            Passage first = g.first();
            Passage last = g.last();
            Passage best = g.best();
            BookRef book = bookRef(first.bookId(), citations.get(first.bookId()));
            List<Gap> gaps = new ArrayList<>();
            if (first.labelStart() == null) {
                gaps.add(Gap.NO_PRINTED_PAGE);
            }
            if (book.edition() == null) {
                gaps.add(Gap.NO_EDITION);
            }
            if (book.authors().isEmpty()) {
                gaps.add(Gap.NO_AUTHOR);
            }
            Place place = place(best, paths.get(best.sectionId()), gaps);
            result.add(new FoundPassage(rank++, best.chunkId(), g.chunks().stream().map(Passage::chunkId).toList(),
                    g.hits(), book, place, PassageText.join(g.chunks()), first.charStart(), first.coreStart(),
                    last.charEnd(), first.textGeneration(), first.pageStart(), last.pageEnd(), first.labelStart(),
                    last.labelEnd(), best.score(), legs.vectorScores().get(best.chunkId()),
                    legs.textScores().get(best.chunkId()), best.vectorRank(), best.textRank(),
                    verdicts.get(best.chunkId()), gaps));
        }
        return result;
    }

    /** @param path the section and its ancestors from the top, null when the section is not in the tree any more */
    private Place place(Passage best, List<Section> path, List<Gap> gaps) {
        if (path == null) {
            gaps.add(Gap.SECTION_KINDS_UNKNOWN);
            List<Step> trail = new ArrayList<>();
            String[] titles = best.headingPath().split(java.util.regex.Pattern.quote(HEADING_SEPARATOR));
            for (int i = 0; i < titles.length; i++) {
                trail.add(new Step(titles[i], i == titles.length - 1 ? best.sectionKind() : null, i + 1));
            }
            boolean chapter = CHAPTER_KINDS.contains(best.sectionKind());
            if (!chapter) {
                gaps.add(Gap.NO_CHAPTER);
            }
            return new Place(best.sectionId(), best.sectionTitle(), best.sectionKind(),
                    chapter ? best.sectionTitle() : null, chapter ? best.sectionKind() : null, best.headingPath(),
                    trail);
        }
        List<Step> trail = new ArrayList<>();
        Section chapter = null;
        for (int i = path.size() - 1; i >= 0; i--) {
            Section s = path.get(i);
            trail.add(0, new Step(s.title(), s.kind(), s.level()));
            if (chapter == null && CHAPTER_KINDS.contains(s.kind())) {
                chapter = s;
            }
        }
        if (chapter == null) {
            gaps.add(Gap.NO_CHAPTER);
        }
        Section section = path.get(path.size() - 1);
        return new Place(section.id(), section.title(), section.kind(), chapter == null ? null : chapter.title(),
                chapter == null ? null : chapter.kind(), best.headingPath(), trail);
    }

    private static BookRef bookRef(UUID id, CatalogSearch.BookCitation citation) {
        if (citation == null) {
            return new BookRef(id, "(unknown book)", List.of(), null);
        }
        return new BookRef(id, citation.title(), citation.authors(), citation.edition());
    }

    private String titleOf(UUID bookId, Map<UUID, String> known) {
        String title = known.get(bookId);
        if (title == null) {
            title = bookRef(bookId, catalog.citations(List.of(bookId)).get(bookId)).title();
            known.put(bookId, title);
        }
        return title;
    }

    // ----- helpers

    private static CallContext purpose(CallContext base, String purpose) {
        return new CallContext(base.traceId(), purpose, base.bookId(), base.conversationId(), base.messageId(),
                base.parentCallId());
    }

    private static String excerpt(String text) {
        String flat = text.replaceAll("\\s+", " ").strip();
        return flat.length() <= 240 ? flat : SafeText.cut(flat, 240) + "…";
    }

    private static int distinctWords(String text) {
        Set<String> words = new HashSet<>();
        for (String w : text.toLowerCase(java.util.Locale.ROOT).split("[^\\p{L}\\p{N}]+")) {
            if (!w.isEmpty()) {
                words.add(w);
            }
        }
        return words.size();
    }

    private static long ms(long startedNanos) {
        return (System.nanoTime() - startedNanos) / 1_000_000L;
    }
}
