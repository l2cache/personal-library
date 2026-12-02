package com.personallibrary.knowledge.internal;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;

import com.personallibrary.catalog.BookService;
import com.personallibrary.catalog.IndexingProgress;
import com.personallibrary.knowledge.KnowledgeStages;
import com.personallibrary.model.CallContext;
import com.personallibrary.model.ClassificationGateway;
import com.personallibrary.model.DecisionAnswer;
import com.personallibrary.model.DecisionCall;
import com.personallibrary.model.DecisionOutcome;
import com.personallibrary.model.PromptRepository;
import com.personallibrary.processing.BookIndex;
import com.personallibrary.processing.BookIndex.PlacedChunk;
import com.personallibrary.processing.EmbeddingSpace;
import com.personallibrary.processing.EmbeddingSpaces;
import com.personallibrary.processing.Stage;
import com.personallibrary.processing.StageContext;
import com.personallibrary.processing.StageKey;
import com.personallibrary.processing.StageMemo;
import com.personallibrary.processing.StageOutcome;
import com.personallibrary.processing.StageWaitingException;
import com.personallibrary.shared.BookId;
import com.personallibrary.shared.UuidV7;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;
import com.personallibrary.shared.SafeText;

/**
 * {@code OVERLAP}: what the book shares with the books of the library that are ready for discovery, and then the book is
 * ready for discovery itself.
 *
 * <ol>
 *   <li><b>Candidates (no model).</b> Up to {@link KnowledgeRules#MAX_ANCHORS} chunks of the book, spread evenly over its
 *       own text, are compared with the chunks of each other ready book in the active embedding space; the
 *       {@link KnowledgeRules#MATCHES_PER_ANCHOR} nearest chunks of a book at a cosine similarity of at least
 *       {@link KnowledgeRules#MATCH_SIMILARITY} are a match, and the matches of two sections are a candidate pair of
 *       sections. With {@code overlap-search: INDEX} the sections that hold one of the nearest chunks of an anchor
 *       (found through the chunk index, {@link #neighbours}) are the only ones whose chunks are compared exactly; with
 *       {@code EXACT} every chunk of every ready book is.</li>
 *   <li><b>Confirmation.</b> The best {@link KnowledgeRules#MAX_CONFIRMED_PAIRS} pairs of two books, by the sum of the
 *       similarities of their matches, go to the decision {@value #DECISION}: a rubric level of how much the two
 *       representative passages say the same ({@code min-level: overlapping}) and, among the concepts both sections
 *       mention, the one they are about (or the headings when the decision names none). A pair below the level is not
 *       stored, but remembered ({@code overlap_check}) so that it is not asked again while neither passage changes. No
 *       generation call.</li>
 *   <li><b>Result.</b> {@code section_overlap} for every confirmed pair, {@code book_overlap} for every pair of books
 *       with at least one, and the readiness of the book for discovery. Pairs are stored once ({@code book_a < book_b}),
 *       and of two books the one that becomes ready later compares the pair; several books run at the same time and
 *       find each other at their commit ({@link KnowledgeLocks}, {@link #COMMIT_LOCK}).</li>
 * </ol>
 */
@Component
class OverlapStage implements Stage {

    static final StageKey KEY = KnowledgeStages.OVERLAP;
    static final String DECISION = "knowledge/section-overlap";
    /** Books whose chunks one statement compares with the anchors; the stage checks its lease between statements. */
    static final int BOOKS_PER_SEARCH = 250;
    /** Pairs of sections whose chunks one statement of the search through the index compares. */
    static final int PAIRS_PER_SEARCH = 4_000;
    /** Index entries one search of the nearest chunks may visit (the iterative scan stops at its limit before that). */
    static final int MAX_SCAN_TUPLES = 400_000;
    /** The advisory lock (first key) every commit of the stage takes, so that the commits are one after the other. */
    static final int COMMIT_LOCK = 0x0E7A;

    /** The candidate pair of two sections of two books. */
    static final class SectionPair {
        final UUID sectionA;
        final UUID sectionB;
        int matches;
        double sum;
        PlacedChunk bestA;
        PlacedChunk bestB;
        double best = -1;
        final List<Map<String, Object>> samples = new ArrayList<>();

        SectionPair(UUID sectionA, UUID sectionB) {
            this.sectionA = sectionA;
            this.sectionB = sectionB;
        }
    }

    /** A pair the decision found overlapping. */
    private record Confirmed(UUID otherBook, SectionPair pair, String level, double score, String topicLabel,
            UUID topicConcept, double similarity) {
    }

    private record Verdict(boolean accepted, String level, Double score, UUID topicConcept) {
    }

    private final BookIndex index;
    private final BookService books;
    private final EmbeddingSpaces spaces;
    private final JdbcClient jdbc;
    private final JsonMapper json;
    private final ClassificationGateway classification;
    private final PromptRepository prompts;
    private final IndexingProgress progress;
    private final KnowledgeLocks locks;
    private final TransactionTemplate transaction;
    /** Called with the book just before each attempt to commit (tests hold the runs of several books here). */
    volatile Consumer<UUID> beforeCommit;
    private final KnowledgeProperties properties;

    OverlapStage(BookIndex index, BookService books, EmbeddingSpaces spaces, JdbcClient jdbc, JsonMapper json,
            ClassificationGateway classification, PromptRepository prompts, IndexingProgress progress,
            KnowledgeLocks locks, TransactionTemplate transaction, KnowledgeProperties properties) {
        this.index = index;
        this.books = books;
        this.spaces = spaces;
        this.jdbc = jdbc;
        this.json = json;
        this.classification = classification;
        this.prompts = prompts;
        this.progress = progress;
        this.locks = locks;
        this.transaction = transaction;
        this.properties = properties;
    }

    @Override
    public StageKey key() {
        return KEY;
    }

    @Override
    public Set<StageKey> after() {
        return Set.of(KnowledgeStages.LINK, StageKey.EMBED);
    }

    @Override
    public int version() {
        return KnowledgeRules.OVERLAP_VERSION;
    }

    @Override
    public boolean enrichment() {
        return true;
    }

    @Override
    public boolean requiresTextLayer() {
        return true;
    }

    @Override
    public StageOutcome runOnline(StageContext context) {
        locks.overlap.enter(context.bookId());
        try {
            return run(context);
        } finally {
            locks.overlap.leave(context.bookId());
        }
    }

    /** What one run has found so far: the matches of the books compared, the verdicts and the counters of the result line. */
    private static final class Run {
        final List<Confirmed> confirmed = new ArrayList<>();
        final Map<UUID, Integer> candidatePairs = new LinkedHashMap<>();
        final Map<UUID, List<PlacedChunk>> outlines = new HashMap<>();
        /** The books compared and their text generation at the moment they were read. */
        final Map<UUID, Long> generations = new LinkedHashMap<>();
        /** The nearest chunks per anchor the index search took (0: the exact search). */
        int neighbours;
        int calls;
        int asked;
        int remembered;
        int failed;
        String problem;
    }

    /** Books ready for discovery appeared that the run has not compared: it compares them too before it commits. */
    private static final class LateBooks extends RuntimeException {
        LateBooks() {
            super(null, null, false, false);
        }
    }

    private StageOutcome run(StageContext context) {
        long started = System.nanoTime();
        BookId bookId = context.bookId();
        UUID self = bookId.value();
        EmbeddingSpace space = spaces.active();
        java.util.Optional<Long> generation = index.chunkGeneration(bookId);
        List<PlacedChunk> mine = generation.isEmpty() ? List.of() : index.contentOutline(bookId);
        if (mine.isEmpty()) {
            return context.complete(t -> {
                clear(t, self);
                progress.setDiscoveryReadiness(bookId, null, 0, null, 0, 0, 0);
                return StageOutcome.skipped("The book has no text of its own to compare");
            });
        }
        if (!index.readyForQuestions(bookId, space.key())) {
            throw new StageWaitingException("the book is not embedded in the active embedding space (" + space.key()
                    + ") yet", null);
        }
        BookService.BookView view = books.view(bookId);
        String title = view.book().identification().title();
        List<UUID> anchors = spread(mine, KnowledgeRules.MAX_ANCHORS).stream().map(PlacedChunk::id).toList();
        Map<UUID, PlacedChunk> mineById = new HashMap<>();
        mine.forEach(c -> mineById.put(c.id(), c));
        boolean byIndex = properties.getOverlapSearch() == KnowledgeProperties.OverlapSearch.INDEX;
        Run run = new Run();
        run.neighbours = byIndex ? neighbours(space) : 0;
        // The books compared are the ones ready when the run looks: first at the start, then again until the commit, which
        // looks under a lock that every commit takes, finds none that were not compared. Of two books that run side by
        // side the one that commits second finds the other ready and compares the pair, exactly once.
        int waits = 0;
        while (true) {
            while (true) {
                Map<UUID, Long> fresh = readyBooks(jdbc, space, self, run.generations);
                if (fresh.isEmpty()) {
                    break;
                }
                // a book compared at an older text generation is compared again, and what the old text gave is dropped
                fresh.keySet().stream().filter(run.generations::containsKey).forEach(stale -> {
                    run.confirmed.removeIf(c -> c.otherBook().equals(stale));
                    run.candidatePairs.remove(stale);
                    run.outlines.remove(stale);
                });
                run.generations.putAll(fresh);
                compare(context, run, space, bookId, title, anchors, mineById, fresh, byIndex);
            }
            Consumer<UUID> seam = beforeCommit;
            if (seam != null) {
                seam.accept(self);
            }
            try {
                return commit(context, run, space, bookId, mine, generation.get(), started);
            } catch (LateBooks late) {
                context.checkActive();
            } catch (CommitLocks.Busy busy) {
                CommitLocks.pause(context, waits++);
            }
        }
    }

    /**
     * The books ready for discovery in the space for the text they have now, in the order they became ready, that are not
     * in {@code compared} with that same text generation (a book whose text was cut again since is found again).
     */
    private static Map<UUID, Long> readyBooks(JdbcClient jdbc, EmbeddingSpace space, UUID self,
            Map<UUID, Long> compared) {
        Map<UUID, Long> found = new LinkedHashMap<>();
        jdbc.sql("""
                SELECT r.book_id, cs.text_generation FROM book_discovery_readiness r
                JOIN chunk_set cs ON cs.book_id = r.book_id AND cs.text_generation = r.text_generation
                WHERE r.space_key = :key AND r.book_id <> :self ORDER BY r.ready_at, r.book_id""")
                .param("key", space.key()).param("self", self)
                .query((rs, n) -> Map.entry(rs.getObject(1, UUID.class), rs.getLong(2))).list()
                .stream().filter(e -> !e.getValue().equals(compared.get(e.getKey())))
                .forEach(e -> found.put(e.getKey(), e.getValue()));
        return found;
    }

    /** The candidate search and the confirmation of the book against these books (all of them ready for discovery). */
    private void compare(StageContext context, Run run, EmbeddingSpace space, BookId bookId, String title,
            List<UUID> anchors, Map<UUID, PlacedChunk> mineById, Map<UUID, Long> fresh, boolean byIndex) {
        List<UUID> others = List.copyOf(fresh.keySet());
        // one pass finds the matches; only the books that have any are read further
        Map<UUID, List<Match>> matches = new LinkedHashMap<>();
        if (byIndex) {
            context.checkActive();
            matchesThroughIndex(context, space, anchors, mineById, bookId.value(), others, run.neighbours).forEach(
                    m -> matches.computeIfAbsent(m.book(), k -> new ArrayList<>()).add(m));
        } else {
            for (int from = 0; from < others.size(); from += BOOKS_PER_SEARCH) {
                context.checkActive();
                matches(space, anchors, others.subList(from, Math.min(others.size(), from + BOOKS_PER_SEARCH))).forEach(
                        m -> matches.computeIfAbsent(m.book(), k -> new ArrayList<>()).add(m));
            }
        }
        context.checkActive();
        Map<UUID, String> titles = new HashMap<>();
        jdbc.sql("SELECT book_id, title FROM book_card WHERE book_id = ANY (CAST(:ids AS uuid[]))")
                .param("ids", uuidArray(matches.keySet())).query((rs, n) -> titles.put(rs.getObject(1, UUID.class),
                        rs.getString(2))).list();
        for (Map.Entry<UUID, List<Match>> found : matches.entrySet()) {
            context.checkActive();
            UUID other = found.getKey();
            List<PlacedChunk> theirs = index.contentOutline(new BookId(other));
            run.outlines.put(other, theirs);
            Map<UUID, PlacedChunk> theirsById = new HashMap<>();
            theirs.forEach(c -> theirsById.put(c.id(), c));
            List<SectionPair> pairs = pairsOf(found.getValue(), mineById, theirsById);
            run.candidatePairs.put(other, pairs.size());
            if (pairs.isEmpty()) {
                continue;
            }
            String otherTitle = titles.getOrDefault(other, "");
            Verdicts verdicts = confirm(context, bookId, title, other, otherTitle, pairs);
            run.failed += verdicts.failed;
            if (verdicts.problem != null) {
                run.problem = verdicts.problem;
            }
            run.calls += verdicts.calls;
            run.asked += verdicts.asked;
            run.remembered += verdicts.remembered;
            for (SectionPair pair : pairs) {
                Verdict v = verdicts.byPair.get(pair);
                if (v == null || !v.accepted()) {
                    continue;
                }
                String name = v.topicConcept() == null ? "" : conceptName(v.topicConcept());
                // a concept that is gone since the decision leaves the headings as the label
                UUID topic = name.isBlank() ? null : v.topicConcept();
                String label = topic != null ? name : pair.bestA.sectionTitle() + " / " + pair.bestB.sectionTitle();
                run.confirmed.add(new Confirmed(other, pair, v.level(), v.score() == null ? 0 : v.score(), label, topic,
                        pair.sum / pair.matches));
            }
        }
    }

    /**
     * The nearest chunks per anchor the index search takes: one per 1,000 chunks of the books that have embeddings in the
     * space, ready for discovery or not (the chunk set each has now, one row per book, nothing is counted), at least
     * {@code overlap-neighbours} and at most {@code overlap-neighbours-max}. The chunks of the books that are not ready and
     * of the sections of the other kinds are among the nearest too, so a larger library, or an import in progress,
     * needs more of them to reach the same sections.
     */
    int neighbours(EmbeddingSpace space) {
        long chunks = jdbc.sql("""
                SELECT coalesce(sum(cs.chunk_count), 0) FROM book_embedding_state s
                JOIN chunk_set cs ON cs.book_id = s.book_id
                WHERE s.space_id = :space AND s.embedded_chunks > 0""")
                .param("space", space.id()).query(Long.class).single();
        int least = properties.getOverlapNeighbours();
        return (int) Math.max(least, Math.min(properties.getOverlapNeighboursMax(), chunks / 1000));
    }

    /** A section of the book and a section of another book that hold near chunks: their chunks are compared exactly. */
    record SectionLink(UUID mine, UUID theirs, UUID book) {
    }

    /**
     * The matches of the anchors through the chunk index: the {@code k} ({@link #neighbours}) nearest
     * chunks of every anchor in the whole library (the HNSW index of the space) say which sections of the books are
     * candidates, and the chunks of those sections are compared with the anchors of the section exactly
     * ({@link #matchesInSections}). The pairs of a book are always in one statement, so the nearest chunks of an anchor
     * within a book are chosen among all of its candidate sections.
     */
    private List<Match> matchesThroughIndex(StageContext context, EmbeddingSpace space, List<UUID> anchors,
            Map<UUID, PlacedChunk> mineById, UUID self, List<UUID> others, int k) {
        List<SectionLink> links = candidateSections(space, anchors, mineById, self, others, k);
        Map<UUID, List<SectionLink>> byBook = new LinkedHashMap<>();
        links.forEach(n -> byBook.computeIfAbsent(n.book(), b -> new ArrayList<>()).add(n));
        List<Match> found = new ArrayList<>();
        List<SectionLink> batch = new ArrayList<>();
        for (List<SectionLink> ofBook : byBook.values()) {
            batch.addAll(ofBook);
            if (batch.size() >= PAIRS_PER_SEARCH) {
                context.checkActive();
                found.addAll(matchesInSections(space, anchors, batch));
                batch.clear();
            }
        }
        if (!batch.isEmpty()) {
            context.checkActive();
            found.addAll(matchesInSections(space, anchors, batch));
        }
        return found;
    }

    /**
     * The pairs of a section of the book and a section (of the compared kinds) of one of {@code books} that hold one of
     * the {@code k} nearest chunks of an anchor of the section, at a similarity of at least
     * {@link KnowledgeRules#MATCH_SIMILARITY}. The search is the index scan of the space's HNSW index (iterative, so that
     * the other-book condition cannot leave fewer than {@code k}); it excludes only the book itself, because a condition
     * on the list of ready books makes the planner sort the whole space instead of using the index, and the books
     * that are not wanted are dropped from the {@code k} found. Sorting and bitmap scans are switched off for the
     * statement so that no estimate can turn the index scan into a scan of every vector.
     */
    List<SectionLink> candidateSections(EmbeddingSpace space, List<UUID> anchors, Map<UUID, PlacedChunk> mineById,
            UUID self, java.util.Collection<UUID> books, int k) {
        String type = EmbeddingSpaces.sqlType(space);
        String sql = "WITH a AS MATERIALIZED (SELECT ea.chunk_id, ea.embedding::" + type + " AS emb FROM chunk_embedding"
                + " ea WHERE ea.space_id = :space AND ea.chunk_id = ANY (CAST(:anchors AS uuid[]))), nn AS MATERIALIZED"
                + " (SELECT a.chunk_id AS anchor, f.chunk_id, f.dist FROM a CROSS JOIN LATERAL (SELECT ce.chunk_id,"
                + " (ce.embedding::" + type + " <=> a.emb) AS dist FROM chunk_embedding ce WHERE ce.space_id = :space"
                + " AND ce.book_id <> :self ORDER BY ce.embedding::" + type + " <=> a.emb LIMIT :k) f) SELECT DISTINCT"
                + " nn.anchor, cb.section_id, cb.book_id FROM nn JOIN chunk cb ON cb.id = nn.chunk_id WHERE nn.dist <="
                + " :dist AND cb.book_id = ANY (CAST(:books AS uuid[])) AND cb.section_kind IN ('PART', 'CHAPTER',"
                + " 'SECTION', 'APPENDIX')";
        Set<String> seen = new java.util.HashSet<>();
        List<SectionLink> links = new ArrayList<>();
        transaction.executeWithoutResult(tx -> {
            jdbc.sql("SELECT set_config('hnsw.iterative_scan', 'relaxed_order', true), set_config('hnsw.ef_search',"
                    + " :ef, true), set_config('hnsw.max_scan_tuples', :scan, true), set_config('enable_sort', 'off',"
                    + " true), set_config('enable_bitmapscan', 'off', true)")
                    .param("ef", Integer.toString(Math.min(1000, Math.max(100, 2 * k))))
                    .param("scan", Integer.toString(MAX_SCAN_TUPLES)).query((rs, n) -> 0).list();
            jdbc.sql(sql).param("space", space.id()).param("anchors", uuidArray(anchors)).param("self", self)
                    .param("k", k).param("dist", 1 - KnowledgeRules.MATCH_SIMILARITY)
                    .param("books", uuidArray(books)).query((rs, n) -> {
                        PlacedChunk anchor = mineById.get(rs.getObject(1, UUID.class));
                        UUID theirs = rs.getObject(2, UUID.class);
                        if (anchor != null && seen.add(anchor.sectionId() + "|" + theirs)) {
                            links.add(new SectionLink(anchor.sectionId(), theirs, rs.getObject(3, UUID.class)));
                        }
                        return 0;
                    }).list();
        });
        return links;
    }

    /**
     * {@link #matches} restricted to the pairs of sections given: the anchors of the book's section against the chunks of
     * the other book's section, exactly, with the same choice of the nearest chunks of an anchor within a book.
     */
    List<Match> matchesInSections(EmbeddingSpace space, List<UUID> anchors, List<SectionLink> pairs) {
        String d = Integer.toString(space.dimensions());
        // the shape of matches(): the anchors are a small MATERIALIZED set, the chunks of the candidate sections are the
        // outer side (read once, the vector copied once with subvector) and each is compared with the anchors of the
        // sections it is linked to in a LATERAL subquery
        return jdbc.sql("WITH anchor AS MATERIALIZED (SELECT ca.id AS chunk_id, ca.section_id AS sec,"
                + " ea.embedding::vector(" + d + ") AS v FROM chunk ca JOIN chunk_embedding ea ON ea.chunk_id = ca.id"
                + " AND ea.space_id = :space WHERE ca.id = ANY (CAST(:anchors AS uuid[]))), link AS MATERIALIZED"
                + " (SELECT DISTINCT p.sa, p.sb FROM unnest(CAST(:mine AS uuid[]), CAST(:theirs AS uuid[])) AS p(sa, sb))"
                + " SELECT x.anchor, x.chunk_id, x.book_id, 1 - x.dist FROM (SELECT y.*, row_number() OVER"
                + " (PARTITION BY y.anchor, y.book_id ORDER BY y.dist, y.chunk_id) AS rn FROM (SELECT m.anchor,"
                + " e.chunk_id, e.book_id, m.dist FROM (SELECT eb.chunk_id, eb.book_id, cb.section_id AS sec,"
                + " subvector(eb.embedding::vector(" + d + "), 1, " + d + ") AS ev FROM chunk cb JOIN chunk_embedding eb"
                + " ON eb.chunk_id = cb.id AND eb.space_id = :space WHERE cb.section_id IN (SELECT sb FROM link) AND"
                + " cb.section_kind IN ('PART', 'CHAPTER', 'SECTION', 'APPENDIX') OFFSET 0) e CROSS JOIN LATERAL"
                + " (SELECT a.chunk_id AS anchor, (e.ev <=> a.v) AS dist FROM anchor a JOIN link l ON l.sa = a.sec"
                + " WHERE l.sb = e.sec OFFSET 0) m WHERE m.dist <= :dist) y) x WHERE x.rn <= :k"
                + " ORDER BY x.book_id, x.anchor, x.dist, x.chunk_id")
                .param("space", space.id()).param("k", KnowledgeRules.MATCHES_PER_ANCHOR)
                .param("mine", uuidArray(pairs.stream().map(SectionLink::mine).toList()))
                .param("theirs", uuidArray(pairs.stream().map(SectionLink::theirs).toList()))
                .param("anchors", uuidArray(anchors)).param("dist", 1 - KnowledgeRules.MATCH_SIMILARITY)
                .query((rs, n) -> new Match(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class),
                        rs.getObject(3, UUID.class), rs.getDouble(4))).list();
    }

    /**
     * Writes the result and makes the book ready, in the one transaction of the stage. Every commit first takes the
     * {@link #COMMIT_LOCK}, so two commits are one after the other; under it the books ready for discovery are looked at
     * once more, and if any was not compared the transaction is given up ({@link LateBooks}) and they are compared.
     */
    private StageOutcome commit(StageContext context, Run run, EmbeddingSpace space, BookId bookId,
            List<PlacedChunk> mine, long gen, long started) {
        UUID self = bookId.value();
        Map<UUID, List<PlacedChunk>> outlines = run.outlines;
        Map<UUID, Long> otherGenerations = run.generations;
        List<Confirmed> confirmed = run.confirmed;
        int calls = run.calls;
        int asked = run.asked;
        int remembered = run.remembered;
        int failed = run.failed;
        String problem = run.problem;
        Map<UUID, Integer> candidatePairs = run.candidatePairs;
        Map<UUID, Long> charsOfSection = new HashMap<>();
        mine.forEach(c -> charsOfSection.merge(c.sectionId(), extent(c), Long::sum));
        long totalChars = mine.stream().mapToLong(OverlapStage::extent).sum();
        Map<UUID, Map<UUID, Long>> theirChars = new HashMap<>();
        Map<UUID, Long> theirTotals = new HashMap<>();
        for (Confirmed c : confirmed) {
            theirChars.computeIfAbsent(c.otherBook(), b -> {
                Map<UUID, Long> perSection = new HashMap<>();
                outlines.get(b).forEach(x -> perSection.merge(x.sectionId(), extent(x), Long::sum));
                theirTotals.put(b, outlines.get(b).stream().mapToLong(OverlapStage::extent).sum());
                return perSection;
            });
        }
        return context.complete(t -> {
            if (!CommitLocks.tryLock(t, COMMIT_LOCK)) {
                throw new CommitLocks.Busy();
            }
            if (!readyBooks(jdbc, space, self, otherGenerations).isEmpty()) {
                throw new LateBooks();
            }
            // the books the result stands on: compared, and still ready at the text that was compared (a book whose
            // readiness was cleared meanwhile, and that has no confirmed pair, was compared but is not counted)
            Map<UUID, Long> readyNow = readyBooks(jdbc, space, self, Map.of());
            long held = otherGenerations.entrySet().stream().filter(e -> e.getValue().equals(readyNow.get(e.getKey())))
                    .count();
            long millis = (System.nanoTime() - started) / 1_000_000;
            String text = confirmed.size() + " overlapping section pairs with "
                    + confirmed.stream().map(Confirmed::otherBook).distinct().count() + " of " + held
                    + " other books ready for discovery (" + candidatePairs.values().stream().mapToInt(i -> i).sum()
                    + " candidate pairs from " + (run.neighbours == 0 ? "the exact search" : "the " + run.neighbours
                            + " nearest chunks of each anchor") + ", " + asked + " asked, " + remembered + " remembered); "
                    + (calls == 0 ? "no model call" : calls + " model calls") + "; " + millis + " ms"
                    + (failed == 0 ? "" : "; " + failed + " pairs could not be decided (" + problem + "), asked again"
                            + " on the next run");
            String degraded = failed == 0 ? null : failed + " section pairs could not be decided: " + problem;
            // what was read must still be what the books are: the text generations are held until this commits
            Long mineNow = generationHeld(t, self);
            if (mineNow == null || mineNow != gen) {
                throw new IllegalStateException("The text of the book changed while it was compared; run again");
            }
            for (UUID other : confirmed.stream().map(Confirmed::otherBook).distinct().toList()) {
                Long theirNow = generationHeld(t, other);
                if (theirNow == null || !theirNow.equals(otherGenerations.get(other))) {
                    throw new IllegalStateException("The text of a compared book changed while it was compared; run"
                            + " again");
                }
            }
            clear(t, self);
            Map<UUID, List<Confirmed>> byBook = new LinkedHashMap<>();
            confirmed.forEach(c -> byBook.computeIfAbsent(c.otherBook(), k -> new ArrayList<>()).add(c));
            for (Map.Entry<UUID, List<Confirmed>> entry : byBook.entrySet()) {
                UUID other = entry.getKey();
                boolean selfFirst = self.compareTo(other) < 0;
                List<PlacedChunk> theirOutline = outlines.get(other);
                Set<UUID> sectionsMine = new java.util.LinkedHashSet<>();
                Set<UUID> sectionsTheirs = new java.util.LinkedHashSet<>();
                for (Confirmed c : entry.getValue()) {
                    sectionsMine.add(c.pair().sectionA);
                    sectionsTheirs.add(c.pair().sectionB);
                    PlacedChunk a = c.pair().bestA;
                    PlacedChunk b = c.pair().bestB;
                    long[] rangeA = range(mine, c.pair().sectionA);
                    long[] rangeB = range(theirOutline, c.pair().sectionB);
                    t.update("""
                            INSERT INTO section_overlap (id, book_a, book_b, section_a, section_b, title_a, title_b,
                                heading_path_a, heading_path_b, char_start_a, char_end_a, char_start_b, char_end_b,
                                pdf_page_a, pdf_page_b, level, score, similarity, topic_label, topic_concept_id,
                                sample_pairs)
                            VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, CAST(? AS jsonb))""",
                            UuidV7.generate(), selfFirst ? self : other, selfFirst ? other : self,
                            selfFirst ? a.sectionId() : b.sectionId(), selfFirst ? b.sectionId() : a.sectionId(),
                            selfFirst ? a.sectionTitle() : b.sectionTitle(),
                            selfFirst ? b.sectionTitle() : a.sectionTitle(),
                            selfFirst ? a.headingPath() : b.headingPath(), selfFirst ? b.headingPath() : a.headingPath(),
                            selfFirst ? rangeA[0] : rangeB[0], selfFirst ? rangeA[1] : rangeB[1],
                            selfFirst ? rangeB[0] : rangeA[0], selfFirst ? rangeB[1] : rangeA[1],
                            selfFirst ? a.pageStart() : b.pageStart(), selfFirst ? b.pageStart() : a.pageStart(),
                            c.level(), c.score(), c.similarity(), c.topicLabel(), c.topicConcept(),
                            samples(c.pair(), selfFirst));
                }
                double ratioMine = sectionsMine.stream().mapToLong(s -> charsOfSection.getOrDefault(s, 0L)).sum()
                        / (double) Math.max(1, totalChars);
                double ratioTheirs = sectionsTheirs.stream()
                        .mapToLong(s -> theirChars.get(other).getOrDefault(s, 0L)).sum()
                        / (double) Math.max(1, theirTotals.get(other));
                long otherGeneration = otherGenerations.get(other);
                t.update("""
                        INSERT INTO book_overlap (book_a, book_b, space_id, score, shared_ratio_a, shared_ratio_b,
                            section_pairs, generation_a, generation_b)
                        VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)""", selfFirst ? self : other, selfFirst ? other : self,
                        space.id(), Math.min(1, Math.max(ratioMine, ratioTheirs)), Math.min(1, selfFirst ? ratioMine
                                : ratioTheirs), Math.min(1, selfFirst ? ratioTheirs : ratioMine),
                        entry.getValue().size(), selfFirst ? gen : otherGeneration, selfFirst ? otherGeneration : gen);
            }
            int[] reading = extractionReading(t, self);
            progress.setDiscoveryReadiness(bookId, space.key(), gen, Instant.now(), reading[0], reading[1],
                    reading[2]);
            return degraded == null ? StageOutcome.done(text) : StageOutcome.degraded(text, degraded);
        });
    }

    /** The book's text generation, read with a share lock so that it cannot change before the transaction ends. */
    private static Long generationHeld(org.springframework.jdbc.core.JdbcTemplate t, UUID book) {
        List<Long> found = t.queryForList("SELECT text_generation FROM chunk_set WHERE book_id = ? FOR SHARE", Long.class,
                book);
        return found.isEmpty() ? null : found.get(0);
    }

    /**
     * What the book is ready with: the parts of its reading that are gaps, the parts left unread because the book has more
     * than the extraction reads, and all the parts it was cut into (not counting the small ones that are not read on their
     * own).
     */
    private static int[] extractionReading(org.springframework.jdbc.core.JdbcTemplate t, UUID book) {
        return t.queryForObject("""
                SELECT count(*) FILTER (WHERE status = 'GAP')::int,
                       count(*) FILTER (WHERE status = 'SKIPPED' AND reason LIKE ? || '%')::int,
                       count(*) FILTER (WHERE status <> 'SKIPPED' OR reason LIKE ? || '%')::int
                FROM knowledge_extraction WHERE book_id = ?""", (rs, n) -> new int[] {rs.getInt(1), rs.getInt(2),
                        rs.getInt(3)}, KnowledgeRules.OVER_LIMIT_PREFIX, KnowledgeRules.OVER_LIMIT_PREFIX, book);
    }

    /** Characters of the book text the chunk covers (its own part, without the overlap with the one before). */
    private static long extent(PlacedChunk c) {
        return Math.max(0, c.charEnd() - c.coreStart());
    }

    private static void clear(org.springframework.jdbc.core.JdbcTemplate t, UUID self) {
        t.update("DELETE FROM section_overlap WHERE book_a = ? OR book_b = ?", self, self);
        t.update("DELETE FROM book_overlap WHERE book_a = ? OR book_b = ?", self, self);
    }

    private String samples(SectionPair pair, boolean selfFirst) {
        List<Map<String, Object>> samples = new ArrayList<>();
        for (Map<String, Object> s : pair.samples) {
            Map<String, Object> sample = new LinkedHashMap<>();
            sample.put("chunkA", selfFirst ? s.get("mine") : s.get("theirs"));
            sample.put("chunkB", selfFirst ? s.get("theirs") : s.get("mine"));
            sample.put("pageA", selfFirst ? s.get("pageMine") : s.get("pageTheirs"));
            sample.put("pageB", selfFirst ? s.get("pageTheirs") : s.get("pageMine"));
            sample.put("similarity", s.get("similarity"));
            samples.add(sample);
        }
        return json.writeValueAsString(samples);
    }

    /** First character, end (exclusive) of the section's own chunks in the book text. */
    private static long[] range(java.util.Collection<PlacedChunk> chunks, UUID section) {
        long start = Long.MAX_VALUE;
        long end = 0;
        for (PlacedChunk c : chunks) {
            if (c.sectionId().equals(section)) {
                start = Math.min(start, c.coreStart());
                end = Math.max(end, c.charEnd());
            }
        }
        return new long[] {start == Long.MAX_VALUE ? 0 : start, end};
    }

    private String conceptName(UUID id) {
        return jdbc.sql("SELECT name FROM concept WHERE id = :id").param("id", id).query(String.class).optional()
                .orElse("");
    }

    // ----------------------------------------------------------------------------------------------- candidates

    /** A chunk of another book that is one of the nearest of an anchor, with its cosine similarity. */
    record Match(UUID anchor, UUID chunk, UUID book, double similarity) {
    }

    /**
     * The matches of the anchors with the chunks of the given books, in one pass: every chunk of a section of those
     * books is compared with every anchor (exact, no index), and of each book the {@link KnowledgeRules#MATCHES_PER_ANCHOR}
     * nearest chunks of an anchor at a similarity of at least {@link KnowledgeRules#MATCH_SIMILARITY} are kept. Only the
     * rows within the distance leave the join, so nothing is sorted but the matches; ties go to the lower chunk id.
     */
    List<Match> matches(EmbeddingSpace space, List<UUID> anchors, List<UUID> books) {
        String d = Integer.toString(space.dimensions());
        // The shape fixes the plan whatever the estimates say (no planner settings): the anchors are a small MATERIALIZED
        // set read once; the chunks of the books are a subquery that cannot be pulled up (OFFSET 0) and drive the scan,
        // and each of its rows is compared with the anchors in a LATERAL subquery (also OFFSET 0), so the big side is
        // always the outer one and is read once, never the materialized inner side of a join (that spilled to a temp file
        // and was rescanned once per anchor). subvector(..., 1, d) copies the vector once per chunk: without it every one
        // of the 300 comparisons detoasts the same 4 KB vector again (18 times slower). No sort, no hash of the big side.
        return jdbc.sql("WITH anchor AS MATERIALIZED (SELECT ea.chunk_id, ea.embedding::vector(" + d + ") AS v FROM"
                + " chunk_embedding ea WHERE ea.space_id = :space AND ea.chunk_id = ANY (CAST(:anchors AS uuid[])))"
                + " SELECT x.anchor, x.chunk_id, x.book_id, 1 - x.dist FROM (SELECT y.*, row_number() OVER"
                + " (PARTITION BY y.anchor, y.book_id ORDER BY y.dist, y.chunk_id) AS rn FROM (SELECT m.anchor,"
                + " e.chunk_id, e.book_id, m.dist FROM (SELECT eb.chunk_id, eb.book_id, subvector(eb.embedding::vector("
                + d + "), 1, " + d + ") AS ev FROM chunk_embedding eb JOIN chunk cb ON cb.id = eb.chunk_id WHERE"
                + " eb.space_id = :space AND eb.book_id = ANY (CAST(:books AS uuid[])) AND cb.section_kind IN ('PART',"
                + " 'CHAPTER', 'SECTION', 'APPENDIX') OFFSET 0) e CROSS JOIN LATERAL (SELECT a.chunk_id AS anchor,"
                + " (e.ev <=> a.v) AS dist FROM anchor a OFFSET 0) m WHERE m.dist <= :dist) y) x WHERE x.rn <= :k"
                + " ORDER BY x.book_id, x.anchor, x.dist, x.chunk_id")
                .param("space", space.id()).param("k", KnowledgeRules.MATCHES_PER_ANCHOR)
                .param("books", uuidArray(books)).param("anchors", uuidArray(anchors))
                .param("dist", 1 - KnowledgeRules.MATCH_SIMILARITY)
                .query((rs, n) -> new Match(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class),
                        rs.getObject(3, UUID.class), rs.getDouble(4))).list();
    }

    private static String uuidArray(java.util.Collection<UUID> ids) {
        return "{" + ids.stream().map(UUID::toString).collect(java.util.stream.Collectors.joining(",")) + "}";
    }

    /** The pairs of sections whose chunks match, best first, at most {@link KnowledgeRules#MAX_CONFIRMED_PAIRS}. */
    static List<SectionPair> pairsOf(List<Match> matches, Map<UUID, PlacedChunk> mine, Map<UUID, PlacedChunk> theirs) {
        Map<String, SectionPair> pairs = new LinkedHashMap<>();
        for (Match match : matches) {
            PlacedChunk a = mine.get(match.anchor());
            PlacedChunk b = theirs.get(match.chunk());
            if (a == null || b == null) {
                continue;
            }
            double similarity = match.similarity();
            SectionPair pair = pairs.computeIfAbsent(a.sectionId() + "|" + b.sectionId(),
                    k -> new SectionPair(a.sectionId(), b.sectionId()));
            pair.matches++;
            pair.sum += similarity;
            if (similarity > pair.best) {
                pair.best = similarity;
                pair.bestA = a;
                pair.bestB = b;
            }
            if (pair.samples.size() < KnowledgeRules.SAMPLE_PAIRS) {
                Map<String, Object> sample = new LinkedHashMap<>();
                sample.put("mine", a.id());
                sample.put("theirs", b.id());
                sample.put("pageMine", a.pageStart());
                sample.put("pageTheirs", b.pageStart());
                sample.put("similarity", Math.round(similarity * 1000) / 1000.0);
                pair.samples.add(sample);
            }
        }
        return pairs.values().stream().sorted(Comparator.comparingDouble((SectionPair p) -> p.sum).reversed()
                .thenComparing(p -> p.bestA.ordinal())).limit(KnowledgeRules.MAX_CONFIRMED_PAIRS).toList();
    }

    private static <T> List<T> spread(List<T> items, int count) {
        if (items.size() <= count) {
            return items;
        }
        List<T> picked = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            picked.add(items.get((int) ((long) i * items.size() / count)));
        }
        return picked;
    }

    // ---------------------------------------------------------------------------------------------- confirmation

    private static final class Verdicts {
        final Map<SectionPair, Verdict> byPair = new LinkedHashMap<>();
        int calls;
        int asked;
        int remembered;
        /** Pairs the model gave no usable answer for (not remembered: they are asked again). */
        int failed;
        String problem;
    }

    /** The decision's verdict for each pair: remembered ones are read, the others asked in groups. */
    private Verdicts confirm(StageContext context, BookId bookId, String title, UUID other, String otherTitle,
            List<SectionPair> pairs) {
        Verdicts result = new Verdicts();
        String promptVersion = Integer.toString(prompts.get(DECISION).version());
        boolean selfFirst = bookId.value().compareTo(other) < 0;
        Map<SectionPair, String> hashes = new LinkedHashMap<>();
        Map<SectionPair, List<Object[]>> concepts = new HashMap<>();
        // pairs with the same input hash have the same question and the same answer (the hash is the memo key): they are
        // asked once, through the first of them, and every one of them gets the verdict
        Map<String, List<SectionPair>> toAsk = new LinkedHashMap<>();
        for (SectionPair pair : pairs) {
            List<Object[]> shared = sharedConcepts(pair);
            concepts.put(pair, shared);
            String hash = StageMemo.hash("OVERLAP", Integer.toString(KnowledgeRules.OVERLAP_VERSION), promptVersion,
                    selfFirst ? pair.bestA.textHash() : pair.bestB.textHash(),
                    selfFirst ? pair.bestB.textHash() : pair.bestA.textHash(), String.join(",", shared.stream()
                            .map(c -> c[0].toString()).toList()));
            hashes.put(pair, hash);
            var memo = jdbc.sql("SELECT accepted, level, score, topic FROM overlap_check WHERE input_hash = :h")
                    .param("h", hash).query((rs, n) -> new Verdict(rs.getBoolean(1), rs.getString(2),
                            (Double) rs.getObject(3), rs.getString(4) == null ? null : UUID.fromString(rs.getString(4))))
                    .optional();
            if (memo.isPresent()) {
                result.byPair.put(pair, memo.get());
                result.remembered++;
            } else {
                toAsk.computeIfAbsent(hash, h -> new ArrayList<>()).add(pair);
            }
        }
        List<List<SectionPair>> distinct = List.copyOf(toAsk.values());
        for (int from = 0; from < distinct.size(); from += KnowledgeRules.OVERLAP_GROUP) {
            context.checkActive();
            List<List<SectionPair>> sameQuestions = distinct.subList(from,
                    Math.min(distinct.size(), from + KnowledgeRules.OVERLAP_GROUP));
            List<SectionPair> group = sameQuestions.stream().map(l -> l.get(0)).toList();
            Map<UUID, String> texts = textsOf(bookId, other, group);
            List<Map<String, Object>> items = new ArrayList<>();
            for (SectionPair pair : group) {
                List<Map<String, Object>> candidates = new ArrayList<>();
                List<Object[]> shared = concepts.get(pair);
                for (int i = 0; i < shared.size(); i++) {
                    candidates.add(Map.of("key", "K" + (i + 1), "name", shared.get(i)[1]));
                }
                items.add(Map.of("key", hashes.get(pair), "titleA", selfFirst ? pair.bestA.headingPath()
                        : pair.bestB.headingPath(), "titleB", selfFirst ? pair.bestB.headingPath()
                                : pair.bestA.headingPath(), "textA", cut(texts.get(selfFirst ? pair.bestA.id()
                                        : pair.bestB.id())), "textB", cut(texts.get(selfFirst ? pair.bestB.id()
                                                : pair.bestA.id())), "candidates", candidates));
            }
            Map<String, Object> variables = Map.of("boundary", "b" + UuidV7.generate().toString().replace("-", "")
                    .substring(20), "bookA", selfFirst ? title : otherTitle, "bookB", selfFirst ? otherTitle : title,
                    "pairs", items);
            DecisionOutcome outcome = StageVendor.call("comparing the book with the library", () ->
                    classification.decide(DecisionCall.of(DECISION, variables,
                            CallContext.of("OVERLAP_CONFIRM").forBook(bookId.value()))));
            result.calls += Math.max(1, outcome.callIds().size());
            for (List<SectionPair> same : sameQuestions) {
                SectionPair pair = same.get(0);
                String key = hashes.get(pair);
                DecisionAnswer overlap = outcome.answer("overlap", key);
                DecisionAnswer topic = outcome.answer("topic", key);
                if (overlap == null || !overlap.isUsable() || topic != null && !topic.isUsable()) {
                    // the model failed or refused: that is not an answer, so it is not remembered and the pair is
                    // asked again on the next run
                    result.failed += same.size();
                    result.problem = overlap == null ? "no answer" : overlap.isUsable() ? topic.problem()
                            : overlap.problem();
                    continue;
                }
                boolean accepted = overlap instanceof DecisionAnswer.Score s && s.accepted();
                String level = overlap instanceof DecisionAnswer.Score s ? s.levelLabel() : null;
                Double score = overlap instanceof DecisionAnswer.Score s ? s.value() : null;
                UUID concept = null;
                if (accepted && topic instanceof DecisionAnswer.Choice choice && choice.accepted()) {
                    List<Object[]> shared = concepts.get(pair);
                    for (int i = 0; i < shared.size(); i++) {
                        if (("K" + (i + 1)).equals(choice.option())) {
                            concept = (UUID) shared.get(i)[0];
                        }
                    }
                }
                Verdict verdict = new Verdict(accepted, level, score, concept);
                for (SectionPair each : same) {
                    result.byPair.put(each, verdict);
                }
                result.asked += same.size();
                UUID callId = outcome.callId();
                context.fenced(t -> t.update("""
                        INSERT INTO overlap_check (input_hash, book_a, book_b, level, score, accepted, topic,
                            llm_call_id)
                        VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                        ON CONFLICT (input_hash) DO UPDATE SET level = EXCLUDED.level, score = EXCLUDED.score,
                            accepted = EXCLUDED.accepted, topic = EXCLUDED.topic, llm_call_id = EXCLUDED.llm_call_id,
                            created_at = now()""", key, selfFirst ? bookId.value() : other,
                        selfFirst ? other : bookId.value(), verdict.level(), verdict.score(), verdict.accepted(),
                        verdict.topicConcept() == null ? null : verdict.topicConcept().toString(), callId));
            }
        }
        return result;
    }

    /** The text of the representative chunks of the pairs, by chunk id (the only text the stage reads of the books). */
    private Map<UUID, String> textsOf(BookId self, UUID other, List<SectionPair> pairs) {
        Map<UUID, String> texts = new HashMap<>();
        index.chunksByIds(self, pairs.stream().flatMap(p -> java.util.stream.Stream.of(p.bestA.id(), p.bestB.id()))
                .toList()).forEach(c -> texts.put(c.id(), c.text()));
        index.chunksByIds(new BookId(other), pairs.stream().flatMap(p -> java.util.stream.Stream.of(p.bestA.id(),
                p.bestB.id())).toList()).forEach(c -> texts.put(c.id(), c.text()));
        return texts;
    }

    /** The concepts both sections of the pair mention: id and name, at most {@link KnowledgeRules#TOPIC_CANDIDATES}. */
    private List<Object[]> sharedConcepts(SectionPair pair) {
        return jdbc.sql("""
                SELECT c.id, c.name FROM concept c
                WHERE EXISTS (SELECT 1 FROM concept_mention m JOIN chunk k ON k.id = m.chunk_id
                              WHERE m.concept_id = c.id AND k.section_id = :a)
                  AND EXISTS (SELECT 1 FROM concept_mention m JOIN chunk k ON k.id = m.chunk_id
                              WHERE m.concept_id = c.id AND k.section_id = :b)
                ORDER BY c.name, c.id LIMIT :limit""").param("a", pair.sectionA).param("b", pair.sectionB)
                .param("limit", KnowledgeRules.TOPIC_CANDIDATES)
                .query((rs, n) -> new Object[] {rs.getObject(1, UUID.class), rs.getString(2)}).list();
    }

    static String cut(String text) {
        return SafeText.cut(text, KnowledgeRules.PASSAGE_CHARS);
    }
}
