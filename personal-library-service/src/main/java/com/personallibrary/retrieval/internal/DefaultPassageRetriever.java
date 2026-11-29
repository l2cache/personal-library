package com.personallibrary.retrieval.internal;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import com.personallibrary.catalog.BookService;
import com.personallibrary.model.CallContext;
import com.personallibrary.model.EmbeddingGateway;
import com.personallibrary.model.TraceContext;
import com.personallibrary.processing.BookIndex;
import com.personallibrary.processing.EmbeddingSpace;
import com.personallibrary.processing.EmbeddingSpaces;
import com.personallibrary.processing.SectionService;
import com.personallibrary.processing.SectionTree;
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
import com.personallibrary.retrieval.RetrievalResult.Note;
import com.personallibrary.retrieval.RetrievalResult.Outcome;
import com.personallibrary.retrieval.RetrievalResult.Stats;
import com.personallibrary.retrieval.RetrievalSettings;
import com.personallibrary.retrieval.RetrievalSettings.SearchMode;
import com.personallibrary.retrieval.RrfFusion;
import com.personallibrary.retrieval.ScopeResolution;
import com.personallibrary.retrieval.ScopeResolver;
import com.personallibrary.retrieval.SearchOptions;
import com.personallibrary.shared.ApiException;
import com.personallibrary.shared.BookId;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

/** See {@link PassageRetriever}; the stages and their rules are in {@code documentation/retrieval/passage-retrieval.md}. */
@Service
class DefaultPassageRetriever implements PassageRetriever {

    /** A multi-book scope with at most this many books is probed book by book for books the pool has nothing of. */
    static final int PROBE_MAX_BOOKS = 24;

    private static final String HEADING_SEPARATOR = " › ";
    private static final Set<Kind> CHAPTER_KINDS = EnumSet.of(Kind.CHAPTER, Kind.APPENDIX);

    private final ScopeResolver resolver;
    private final PassageSearch search;
    private final EmbeddingSpaces spaces;
    private final EmbeddingGateway embeddings;
    private final NeighbourExpander expander;
    private final RelevanceFilter relevance;
    private final BookService books;
    private final SectionService sections;
    private final BookIndex index;

    DefaultPassageRetriever(ScopeResolver resolver, PassageSearch search, EmbeddingSpaces spaces,
            EmbeddingGateway embeddings, NeighbourExpander expander, RelevanceFilter relevance, BookService books,
            SectionService sections, BookIndex index) {
        this.resolver = resolver;
        this.search = search;
        this.spaces = spaces;
        this.embeddings = embeddings;
        this.expander = expander;
        this.relevance = relevance;
        this.books = books;
        this.sections = sections;
        this.index = index;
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
            int cut = query.offsetByCodePoints(0, Math.min(query.codePointCount(0, query.length()), MAX_QUERY_CHARS));
            query = query.substring(0, Math.min(cut, MAX_QUERY_CHARS));
            notes.add(Note.QUERY_TRUNCATED);
        }
        UUID trace = context != null && context.traceId() != null ? context.traceId()
                : (TraceContext.current() != null ? TraceContext.current() : TraceContext.newTraceId());
        CallContext base = context != null ? context : CallContext.of("SEARCH");
        base = new CallContext(trace, base.purpose(), base.bookId(), base.conversationId(), base.messageId(),
                base.parentCallId());
        if (!resolution.usable()) {
            return new RetrievalResult(Outcome.SCOPE_UNUSABLE, query, resolution, settings, List.of(), List.of(),
                    new Stats(trace, 0, 0, 0, 0, 0, 0, null, null, List.of(), null, resolveMs, 0, 0, 0, 0,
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

        // the legs and the pool
        t = System.nanoTime();
        Legs legs = legs(scope, query, vector, options, settings, mode, settings.candidates());
        List<Passage> pool = legs.pool();
        int selectionSize = settings.relevance().enabled()
                ? Math.max(settings.limit(), settings.relevance().maxCandidates()) : settings.limit();
        int probed = 0;
        List<Passage> selected;
        boolean manyBooks = resolution.bookCount() > 1;
        if (manyBooks && settings.diversify()) {
            if (settings.perBookMin() > 0 && resolution.bookCount() <= PROBE_MAX_BOOKS) {
                Map<UUID, Integer> present = new HashMap<>();
                Set<UUID> pooled = new HashSet<>();
                pool.forEach(p -> {
                    present.merge(p.bookId(), 1, Integer::sum);
                    pooled.add(p.chunkId());
                });
                List<Passage> probes = new ArrayList<>();
                for (UUID book : resolution.bookIds()) {
                    if (present.getOrDefault(book, 0) < settings.perBookMin()) {
                        List<Passage> found = probe(PassageScope.books(List.of(book)), query, vector, options,
                                settings, mode);
                        int before = probes.size();
                        found.stream().filter(p -> !pooled.contains(p.chunkId())).forEach(probes::add);
                        if (probes.size() > before) {
                            probed++;
                        }
                    }
                }
                if (!probes.isEmpty()) {
                    pool = new ArrayList<>(pool);
                    pool.addAll(probes);
                }
            }
            int max = (int) Math.ceil(settings.effectivePerBookMax() * selectionSize / (double) settings.limit());
            selected = Diversifier.select(pool, selectionSize, settings.perBookMin(), Math.max(max, settings.perBookMin()));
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
        if (settings.relevance().enabled() && !selected.isEmpty()) {
            List<Passage> candidates = selected.size() > settings.relevance().maxCandidates()
                    ? selected.subList(0, settings.relevance().maxCandidates()) : selected;
            if (candidates.size() < selected.size()) {
                notes.add(Note.RELEVANCE_CANDIDATES_BOUNDED);
            }
            RelevanceFilter.Judgement judgement = relevance.judge(query, candidates, settings.relevance(),
                    purpose(base, "SEARCH_RELEVANCE"));
            judged = judgement.judged();
            memoised = judgement.memoised();
            decisionCalls = judgement.callIds();
            relevanceModel = judgement.model();
            Map<UUID, RelevanceFilter.Verdict> byChunk = new HashMap<>();
            judgement.verdicts().forEach(v -> byChunk.put(v.chunkId(), v));
            Set<UUID> keep = new LinkedHashSet<>();
            candidates.forEach(p -> {
                if (byChunk.get(p.chunkId()).relevant()) {
                    keep.add(p.chunkId());
                }
            });
            Set<UUID> keptAnyway = new HashSet<>();
            if (keep.size() < settings.relevance().minKept()) {
                candidates.stream().filter(p -> !keep.contains(p.chunkId()))
                        .sorted(Comparator.comparingDouble((Passage p) -> {
                            Double probability = byChunk.get(p.chunkId()).probability();
                            return probability == null ? -1 : probability;
                        }).reversed())
                        .limit(settings.relevance().minKept() - keep.size())
                        .forEach(p -> keptAnyway.add(p.chunkId()));
            }
            hits = new ArrayList<>();
            for (Passage p : candidates) {
                RelevanceFilter.Verdict v = byChunk.get(p.chunkId());
                boolean kept = keep.contains(p.chunkId());
                boolean anyway = keptAnyway.contains(p.chunkId());
                if (kept || anyway) {
                    if (hits.size() < settings.limit()) {
                        hits.add(p);
                        if (v.probability() != null) {
                            verdicts.put(p.chunkId(), new FoundPassage.RelevanceVerdict(v.probability(), kept, anyway));
                        }
                    }
                } else {
                    dropped.add(new Dropped(p.chunkId(), p.bookId(), null, p.headingPath(), excerpt(p.text()),
                            v.probability()));
                }
            }
        } else if (hits.size() > settings.limit()) {
            hits = hits.subList(0, settings.limit());
        }
        long filterMs = ms(t);

        // neighbours, merging and the citation data
        t = System.nanoTime();
        List<NeighbourExpander.Group> groups = expander.expand(hits, settings.neighbours(),
                settings.maxMergedChunks(), kinds);
        List<FoundPassage> found = describe(groups, legs, verdicts, space.key());
        Map<UUID, String> titles = new HashMap<>();
        found.forEach(f -> titles.put(f.book().id(), f.book().title()));
        List<Dropped> namedDrops = new ArrayList<>();
        for (Dropped d : dropped) {
            namedDrops.add(new Dropped(d.chunkId(), d.bookId(), titleOf(d.bookId(), titles), d.headingPath(),
                    d.excerpt(), d.probability()));
        }
        long expandMs = ms(t);

        if (mode != SearchMode.VECTOR && distinctWords(query) > 32) {
            notes.add(Note.FULL_TEXT_TERMS_LIMITED);
        }
        Stats stats = new Stats(trace, legs.vectorCount(), legs.textCount(), legs.pool().size(), probed, judged,
                memoised, embeddingCall, embeddingTokens, decisionCalls, relevanceModel, resolveMs, embedMs, searchMs,
                filterMs, expandMs, ms(started));
        return new RetrievalResult(found.isEmpty() ? Outcome.NO_MATCHES : Outcome.FOUND, query, resolution, settings,
                found, namedDrops, stats, notes);
    }

    // ----- legs

    private record Legs(List<Passage> pool, Map<UUID, Double> vectorScores, Map<UUID, Double> textScores,
            int vectorCount, int textCount) {
    }

    private Legs legs(PassageScope scope, String query, float[] vector, SearchOptions options,
            RetrievalSettings settings, SearchMode mode, int poolLimit) {
        List<Passage> vectorHits = mode == SearchMode.FULL_TEXT ? List.of() : search.vector(scope, vector, options);
        List<Passage> textHits = mode == SearchMode.VECTOR ? List.of() : search.fullText(scope, query, options);
        Map<UUID, Double> vectorScores = new HashMap<>();
        Map<UUID, Double> textScores = new HashMap<>();
        vectorHits.forEach(p -> vectorScores.put(p.chunkId(), p.score()));
        textHits.forEach(p -> textScores.put(p.chunkId(), p.score()));
        List<Passage> pool = switch (mode) {
            case HYBRID -> RrfFusion.fuse(vectorHits, textHits, settings.vectorWeight(), settings.textWeight(),
                    settings.rrfK(), poolLimit);
            case VECTOR -> vectorHits;
            case FULL_TEXT -> textHits;
        };
        return new Legs(pool, vectorScores, textScores, vectorHits.size(), textHits.size());
    }

    /** The best passages of one book on its own: the book had nothing in the pool. */
    private List<Passage> probe(PassageScope scope, String query, float[] vector, SearchOptions options,
            RetrievalSettings settings, SearchMode mode) {
        SearchOptions probeOptions = new SearchOptions(options.spaceKey(), settings.perBookMin(),
                Math.max(settings.perBookMin() * 4, 12), options.kinds());
        Legs legs = legs(scope, query, vector, probeOptions, settings, mode, probeOptions.candidates());
        List<Passage> pool = legs.pool();
        return pool.size() > settings.perBookMin() ? pool.subList(0, settings.perBookMin()) : pool;
    }

    // ----- the citation data

    private List<FoundPassage> describe(List<NeighbourExpander.Group> groups, Legs legs,
            Map<UUID, FoundPassage.RelevanceVerdict> verdicts, String spaceKey) {
        Set<UUID> bookIds = new LinkedHashSet<>();
        groups.forEach(g -> bookIds.add(g.first().bookId()));
        Map<UUID, BookRef> bookRefs = new HashMap<>();
        Map<UUID, Optional<SectionTree>> trees = new HashMap<>();
        for (UUID id : bookIds) {
            bookRefs.put(id, bookRef(id));
            trees.put(id, sections.tree(new BookId(id)));
        }
        Map<UUID, BookIndex.Readiness> readiness = index.readiness(bookIds, spaceKey);
        List<FoundPassage> result = new ArrayList<>();
        int rank = 1;
        for (NeighbourExpander.Group g : groups) {
            Passage first = g.first();
            Passage last = g.last();
            Passage best = g.best();
            BookRef book = bookRefs.get(first.bookId());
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
            Place place = place(best, trees.get(first.bookId()), gaps);
            BookIndex.Readiness r = readiness.get(first.bookId());
            long generation = r != null && r.chunkGeneration() != null ? r.chunkGeneration() : -1;
            result.add(new FoundPassage(rank++, best.chunkId(), g.chunks().stream().map(Passage::chunkId).toList(),
                    g.hits(), book, place, PassageText.join(g.chunks()), first.charStart(), first.coreStart(),
                    last.charEnd(), generation, first.pageStart(), last.pageEnd(), first.labelStart(), last.labelEnd(),
                    best.score(), legs.vectorScores().get(best.chunkId()), legs.textScores().get(best.chunkId()),
                    best.vectorRank(), best.textRank(), verdicts.get(best.chunkId()), gaps));
        }
        return result;
    }

    private Place place(Passage best, Optional<SectionTree> tree, List<Gap> gaps) {
        Section section = tree.flatMap(t -> t.sections().stream().filter(s -> s.id().equals(best.sectionId()))
                .findFirst()).orElse(null);
        if (tree.isEmpty() || section == null) {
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
        Map<UUID, Section> byId = new HashMap<>();
        tree.get().sections().forEach(s -> byId.put(s.id(), s));
        List<Step> trail = new ArrayList<>();
        Section chapter = null;
        for (Section s = section; s != null; s = s.parentId() == null ? null : byId.get(s.parentId())) {
            trail.add(0, new Step(s.title(), s.kind(), s.level()));
            if (chapter == null && CHAPTER_KINDS.contains(s.kind())) {
                chapter = s;
            }
        }
        if (chapter == null) {
            gaps.add(Gap.NO_CHAPTER);
        }
        return new Place(section.id(), section.title(), section.kind(), chapter == null ? null : chapter.title(),
                chapter == null ? null : chapter.kind(), best.headingPath(), trail);
    }

    private BookRef bookRef(UUID id) {
        BookService.BookView view = books.view(new BookId(id));
        var identification = view.book().identification();
        String title = identification != null && identification.title() != null ? identification.title()
                : view.book().originalFilename();
        String edition = identification == null || identification.edition() == null
                || identification.edition().isBlank() ? null : identification.edition();
        return new BookRef(id, title, view.authors().stream().map(a -> a.displayName()).toList(), edition);
    }

    private String titleOf(UUID bookId, Map<UUID, String> known) {
        String title = known.get(bookId);
        if (title == null) {
            title = bookRef(bookId).title();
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
        return flat.length() <= 240 ? flat : flat.substring(0, 240) + "…";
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
