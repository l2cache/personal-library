package com.personallibrary.knowledge.internal;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;

import com.personallibrary.catalog.Author;
import com.personallibrary.catalog.BookService;
import com.personallibrary.knowledge.KnowledgeStages;
import com.personallibrary.processing.BookIndex;
import com.personallibrary.processing.BookIndex.PlacedChunk;
import com.personallibrary.processing.Stage;
import com.personallibrary.processing.StageContext;
import com.personallibrary.processing.StageKey;
import com.personallibrary.processing.StageOutcome;
import com.personallibrary.shared.BookId;
import com.personallibrary.shared.UuidV7;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * {@code LINK_KNOWLEDGE}: turns what {@code EXTRACT_KNOWLEDGE} read into the library's knowledge graph.
 *
 * <ol>
 *   <li><b>Concepts.</b> Each concept name of the book becomes a concept of the library ({@link ConceptLinker}: the same
 *       name, an alias, a decision among the nearest concepts, or a new concept). The mentions and relations of the book
 *       are written against the concepts they became, with the place of each in the book text and its PDF page.</li>
 *   <li><b>References.</b> Each referenced work is stored once with its mentions (where the author names it, exactly when
 *       the quoted words were found) and resolved to a book of the library when one is the work
 *       ({@link ReferenceResolver}); then the unresolved references of the other books are asked about again if the book
 *       just linked could be the work they name.</li>
 * </ol>
 *
 * The stage writes the graph of one book (its mentions, relations, references) anew each time, in the transaction that
 * completes it; the concepts, aliases and the decisions' memory ({@code book_concept_link}, {@code work_reference}) are
 * kept between runs, so a run that repeats asks no model. Several books are linked at the same time
 * ({@link KnowledgeLocks}, {@code link-concurrency}): the slow part of a run (the model and the search among the concepts)
 * writes nothing, and the writes of a book are one commit under an advisory lock that checks what the books committed
 * meanwhile (see {@link ConceptLinker}). The model decisions run online in both indexing modes.
 */
@Component
class LinkKnowledgeStage implements Stage {

    static final StageKey KEY = KnowledgeStages.LINK;

    private record MentionDraft(UUID chunk, String kind, String statement) {
    }

    private static final class ConceptDraft {
        final String norm;
        final String name;
        String description = "";
        final List<MentionDraft> mentions = new ArrayList<>();

        ConceptDraft(String norm, String name) {
            this.norm = norm;
            this.name = name;
        }
    }

    private record RelationDraft(String from, String to, String type, UUID chunk) {
    }

    private record ReferenceMention(UUID chunk, String quote, Integer start, Integer end) {
    }

    private static final class ReferenceDraft {
        final String key;
        final String title;
        List<String> authors = List.of();
        Integer year;
        final List<ReferenceMention> mentions = new ArrayList<>();

        ReferenceDraft(String key, String title) {
            this.key = key;
            this.title = title;
        }
    }

    private final BookIndex index;
    private final BookService books;
    private final JdbcClient jdbc;
    private final JsonMapper json;
    private final ConceptLinker linker;
    private final ReferenceResolver resolver;
    private final KnowledgeLocks locks;
    /** Called with the book after its names are decided and before its commit (tests hold the runs here). */
    volatile Consumer<UUID> beforeCommit;
    /** Called with the book when its commit has been written. */
    volatile Consumer<UUID> afterCommit;
    /** Whether the commit checks what the books committed meanwhile (tests switch it off to show what it prevents). */
    volatile boolean recheck = true;

    LinkKnowledgeStage(BookIndex index, BookService books, JdbcClient jdbc, JsonMapper json, ConceptLinker linker,
            ReferenceResolver resolver, KnowledgeLocks locks) {
        this.index = index;
        this.books = books;
        this.jdbc = jdbc;
        this.json = json;
        this.linker = linker;
        this.resolver = resolver;
        this.locks = locks;
    }

    @Override
    public StageKey key() {
        return KEY;
    }

    @Override
    public Set<StageKey> after() {
        return Set.of(KnowledgeStages.EXTRACT);
    }

    @Override
    public int version() {
        return KnowledgeRules.LINK_STAGE_VERSION;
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
        locks.link.enter(context.bookId());
        try {
            return link(context);
        } finally {
            locks.link.leave(context.bookId());
        }
    }

    private StageOutcome link(StageContext context) {
        BookId bookId = context.bookId();
        Optional<Long> generation = index.chunkGeneration(bookId);
        if (generation.isEmpty()) {
            return context.complete(t -> {
                clear(t, bookId);
                return StageOutcome.skipped("The book has no chunks");
            });
        }
        BookService.BookView view = books.view(bookId);
        String title = view.book().identification().title();
        String authors = String.join(", ", view.authors().stream().map(Author::displayName).toList());
        Map<String, ConceptDraft> concepts = new LinkedHashMap<>();
        Map<String, RelationDraft> relations = new LinkedHashMap<>();
        Map<String, ReferenceDraft> references = new LinkedHashMap<>();
        aggregate(bookId, concepts, relations, references);

        Set<UUID> wanted = new LinkedHashSet<>();
        concepts.values().forEach(c -> c.mentions.forEach(m -> wanted.add(m.chunk())));
        relations.values().forEach(r -> wanted.add(r.chunk()));
        references.values().forEach(r -> r.mentions.forEach(m -> wanted.add(m.chunk())));
        Map<UUID, PlacedChunk> chunks = new LinkedHashMap<>();
        index.chunksByIds(bookId, wanted).forEach(c -> chunks.put(c.id(), c));

        // a concept keeps only the places that are still in the book; a concept with none is not in the graph
        List<ConceptDraft> kept = concepts.values().stream()
                .peek(c -> c.mentions.removeIf(m -> !chunks.containsKey(m.chunk())))
                .filter(c -> !c.mentions.isEmpty())
                .sorted(Comparator.comparingInt((ConceptDraft c) -> c.mentions.size()).reversed())
                .limit(KnowledgeRules.MAX_BOOK_CONCEPTS).toList();

        List<ConceptLinker.Draft> drafts = kept.stream().map(c -> new ConceptLinker.Draft(c.norm, c.name,
                c.description, c.mentions.get(0).statement())).toList();
        ConceptLinker.Plan plan = linker.decide(context, bookId, title, authors.isBlank() ? "unknown" : authors,
                drafts);
        Consumer<UUID> seam = beforeCommit;
        if (seam != null) {
            seam.accept(bookId.value());
        }
        long gen = generation.get();
        Written written = commit(context, plan, kept, relations, chunks, gen);
        Consumer<UUID> after = afterCommit;
        if (after != null) {
            after.accept(bookId.value());
        }

        int referenceCount = writeReferences(context, bookId, gen, chunks, references);
        ReferenceResolver.Result resolution = resolver.decideBook(context, bookId, title,
                authors.isBlank() ? "unknown" : authors);
        ReferenceResolver.Result others = resolver.decideOthers(context, bookId);

        int failed = plan.failed + resolution.failed + others.failed;
        String problem = plan.problem != null ? plan.problem : resolution.problem != null ? resolution.problem
                : others.problem;
        long resolved = jdbc.sql("SELECT count(*) FROM work_reference WHERE citing_book_id = :id AND resolved_book_id"
                + " IS NOT NULL").param("id", bookId.value()).query(Long.class).single();
        int modelCalls = plan.calls + plan.embedCalls + resolution.calls + others.calls;
        String text = kept.size() + " concepts (" + plan.exact + " known by name, "
                + plan.mergedWithOthers + " merged with concepts of other books, " + plan.mergedWithThisBook
                + " merged with concepts of this book, " + plan.created + " new"
                + (plan.unsure == 0 ? "" : ", " + plan.unsure + " not sure enough to merge")
                + (plan.reused == 0 ? "" : ", " + plan.reused + " reused") + "), " + written.mentions + " mentions, "
                + written.relations + " relations, " + referenceCount + " referenced works (" + resolved
                + " in the library"
                + (others.resolved == 0 ? "" : "; " + others.resolved + " references of other books now resolved")
                + "); " + (modelCalls == 0 ? "no model call" : modelCalls + " model calls"
                        + (others.calls == 0 ? "" : ", " + others.calls + " of them for references of other books"))
                + "; commit " + plan.lockMillis + " ms under the lock"
                + (plan.redecided == 0 ? "" : "; " + plan.redecided + " names decided again at the commit, after other"
                        + " books committed")
                + (failed == 0 ? "" : "; " + failed + " questions got no usable answer (" + problem + "), asked again"
                        + " on the next run");
        String degraded = failed == 0 ? null : failed + " questions about concepts or references got no usable answer: "
                + problem;
        return context.complete(t -> degraded == null ? StageOutcome.done(text) : StageOutcome.degraded(text, degraded));
    }

    private static final Logger log = LoggerFactory.getLogger(LinkKnowledgeStage.class);
    /** Rounds of deciding again after which the run says so, and after which it gives up (and is run again). */
    private static final int WARN_ROUNDS = 5;
    private static final int MAX_ROUNDS = 20;

    private record Written(int mentions, int relations) {
    }

    /**
     * The commit of the concepts and of the graph of the book, in one transaction under {@link ConceptLinker#COMMIT_LOCK}
     * (so the commits of the books linked at the same time are one after the other). Under the lock the plan is checked
     * against what the books that committed meanwhile made ({@link ConceptLinker#verify}); the names that changed are
     * decided again outside the lock and the commit is tried again.
     */
    private Written commit(StageContext context, ConceptLinker.Plan plan, List<ConceptDraft> kept,
            Map<String, RelationDraft> relations, Map<UUID, PlacedChunk> chunks, long gen) {
        BookId bookId = plan.book;
        int rounds = 0;
        int waits = 0;
        while (true) {
            context.checkActive();
            // what the books that committed meanwhile changed is looked at before the lock is asked for, so that the work
            // under it is only about what was created since
            Set<Integer> early = recheck ? linker.precheck(plan) : Set.of();
            if (early.isEmpty()) {
                Attempt attempt = context.fenced(t -> {
                    if (!CommitLocks.tryLock(t, ConceptLinker.COMMIT_LOCK)) {
                        return new Attempt(true, Set.of(), null, 0, 0);
                    }
                    long started = System.nanoTime();
                    Set<Integer> late = recheck ? linker.verify(t, plan) : Set.of();
                    long verified = System.nanoTime();
                    if (!late.isEmpty()) {
                        return new Attempt(false, late, null, (verified - started) / 1_000_000, 0);
                    }
                    linker.write(t, plan);
                    Written written = writeGraph(t, bookId, plan.concepts(), kept, relations, chunks, gen);
                    long finished = System.nanoTime();
                    return new Attempt(false, Set.of(), written, (verified - started) / 1_000_000,
                            (finished - verified) / 1_000_000);
                });
                if (attempt.busy()) {
                    CommitLocks.pause(context, waits++);
                    continue;
                }
                if (attempt.again().isEmpty()) {
                    plan.lockMillis = attempt.verifyMillis() + attempt.writeMillis();
                    log.info("LINK_KNOWLEDGE commit of book {}: lock held {} ms (verify {} ms, write {} ms), {} names decided"
                            + " again in {} rounds", bookId.value(), plan.lockMillis, attempt.verifyMillis(),
                            attempt.writeMillis(), plan.redecided, rounds);
                    return attempt.written();
                }
                early = attempt.again();
            }
            if (++rounds == WARN_ROUNDS) {
                log.warn("LINK_KNOWLEDGE of book {} found the library changed {} times before its commit", bookId.value(),
                        rounds);
            }
            if (rounds >= MAX_ROUNDS) {
                // the stage fails and the engine runs it again, which decides against the library as it is then
                throw new IllegalStateException("The concepts of the library changed " + rounds + " times while the book"
                        + " was linked; run again");
            }
            linker.redecide(context, plan, early);
        }
    }

    /** One try of the commit transaction: the lock was busy, or what to decide again, or what was written. */
    private record Attempt(boolean busy, Set<Integer> again, Written written, long verifyMillis, long writeMillis) {
    }

    /** The mentions and relations of the book anew, against the concepts its names became; the links of names it no longer has go. */
    private Written writeGraph(JdbcTemplate t, BookId bookId, Map<String, UUID> conceptOf, List<ConceptDraft> kept,
            Map<String, RelationDraft> relations, Map<UUID, PlacedChunk> chunks, long gen) {
        List<RelationDraft> keptRelations = relations.values().stream()
                .filter(r -> conceptOf.containsKey(r.from()) && conceptOf.containsKey(r.to())
                        && !conceptOf.get(r.from()).equals(conceptOf.get(r.to())))
                .toList();
        t.update("DELETE FROM concept_mention WHERE book_id = ?", bookId.value());
        t.update("DELETE FROM concept_relation WHERE book_id = ?", bookId.value());
        List<Object[]> rows = new ArrayList<>();
        for (ConceptDraft c : kept) {
            UUID concept = conceptOf.get(c.norm);
            if (concept == null) {
                continue; // not linked now: the model gave no answer for the name
            }
            for (MentionDraft m : c.mentions) {
                PlacedChunk chunk = chunks.get(m.chunk());
                rows.add(new Object[] {UuidV7.generate(), concept, bookId.value(), chunk.id(), chunk.sectionId(),
                        m.kind(), m.statement(), gen, chunk.coreStart(), chunk.charEnd(), chunk.pageStart()});
            }
        }
        t.batchUpdate("""
                INSERT INTO concept_mention (id, concept_id, book_id, chunk_id, section_id, kind, statement,
                    text_generation, char_start, char_end, pdf_page)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""", rows);
        Map<String, Integer> support = new LinkedHashMap<>();
        Map<String, RelationDraft> unique = new LinkedHashMap<>();
        for (RelationDraft r : keptRelations) {
            String key = conceptOf.get(r.from()) + "|" + conceptOf.get(r.to()) + "|" + r.type();
            unique.putIfAbsent(key, r);
            support.merge(key, 1, Integer::sum);
        }
        unique.forEach((key, r) -> t.update("""
                INSERT INTO concept_relation (id, from_concept_id, to_concept_id, type, book_id, evidence_chunk_id,
                    support) VALUES (?, ?, ?, ?, ?, ?, ?)""", UuidV7.generate(), conceptOf.get(r.from()),
                conceptOf.get(r.to()), r.type(), bookId.value(), r.chunk(), support.get(key)));
        t.update("DELETE FROM book_concept_link WHERE book_id = ? AND NOT (normalized_name = ANY (?))", ps -> {
            ps.setObject(1, bookId.value());
            ps.setArray(2, ps.getConnection().createArrayOf("text", conceptOf.keySet().toArray()));
        });
        t.update("""
                DELETE FROM concept c WHERE NOT EXISTS (SELECT 1 FROM concept_mention m WHERE m.concept_id = c.id)
                  AND NOT EXISTS (SELECT 1 FROM book_concept_link l WHERE l.concept_id = c.id)""");
        return new Written(rows.size(), keptRelations.size());
    }

    private static void clear(JdbcTemplate t, BookId bookId) {
        t.update("DELETE FROM concept_mention WHERE book_id = ?", bookId.value());
        t.update("DELETE FROM concept_relation WHERE book_id = ?", bookId.value());
        t.update("DELETE FROM book_concept_link WHERE book_id = ?", bookId.value());
        t.update("DELETE FROM work_reference WHERE citing_book_id = ?", bookId.value());
    }

    // ---------------------------------------------------------------------------------------------- references

    /** Writes the references and their mentions of the book anew (resolutions stay); returns how many there are. */
    private int writeReferences(StageContext context, BookId bookId, long generation, Map<UUID, PlacedChunk> chunks,
            Map<String, ReferenceDraft> references) {
        List<ReferenceDraft> kept = references.values().stream()
                .peek(r -> r.mentions.removeIf(m -> !chunks.containsKey(m.chunk())))
                .filter(r -> !r.mentions.isEmpty()).limit(KnowledgeRules.MAX_BOOK_REFERENCES).toList();
        // the place of each mention: the quoted words when they were found, otherwise the chunk's own text
        record Placed(ReferenceDraft ref, ReferenceMention mention, long start, long end, int page, boolean exact) {
        }
        List<Placed> placed = new ArrayList<>();
        for (ReferenceDraft r : kept) {
            for (ReferenceMention m : r.mentions.stream().limit(KnowledgeRules.MENTIONS_PER_REFERENCE).toList()) {
                PlacedChunk chunk = chunks.get(m.chunk());
                boolean exact = m.start() != null && m.end() != null;
                long start = exact ? chunk.coreStart() + m.start() : chunk.coreStart();
                long end = exact ? chunk.coreStart() + m.end() : chunk.charEnd();
                int page = exact ? index.pageSpan(bookId.value(), generation, start, end)
                        .map(BookIndex.PageSpan::startPage).orElse(chunk.pageStart()) : chunk.pageStart();
                placed.add(new Placed(r, m, start, end, page, exact));
            }
        }
        context.fenced(t -> {
            for (ReferenceDraft r : kept) {
                String raw = r.mentions.get(0).quote().isBlank() ? r.title : r.mentions.get(0).quote();
                t.update("""
                        INSERT INTO work_reference (id, citing_book_id, normalized_key, title, authors, year, raw_text,
                            resolution)
                        VALUES (?, ?, ?, ?, ?, ?, ?, 'UNDECIDED')
                        ON CONFLICT (citing_book_id, normalized_key) DO UPDATE SET title = EXCLUDED.title,
                            authors = EXCLUDED.authors, year = EXCLUDED.year, raw_text = EXCLUDED.raw_text""",
                        UuidV7.generate(), bookId.value(), r.key, r.title, r.authors.toArray(new String[0]), r.year,
                        raw);
            }
            t.update("DELETE FROM work_reference WHERE citing_book_id = ? AND NOT (normalized_key = ANY (?))", ps -> {
                ps.setObject(1, bookId.value());
                ps.setArray(2, ps.getConnection().createArrayOf("text", kept.stream().map(r -> r.key).toArray()));
            });
            t.update("DELETE FROM work_reference_mention WHERE work_reference_id IN (SELECT id FROM work_reference"
                    + " WHERE citing_book_id = ?)", bookId.value());
            for (Placed p : placed) {
                t.update("""
                        INSERT INTO work_reference_mention (id, work_reference_id, chunk_id, text_generation,
                            char_start, char_end, pdf_page, quote, exact)
                        VALUES (?, (SELECT id FROM work_reference WHERE citing_book_id = ? AND normalized_key = ?), ?, ?,
                            ?, ?, ?, ?, ?)""", UuidV7.generate(), bookId.value(), p.ref().key, p.mention().chunk(),
                        generation, p.start(), p.end(), p.page(),
                        p.mention().quote().isBlank() ? p.ref().title : p.mention().quote(), p.exact());
            }
            return null;
        });
        return kept.size();
    }

    // ----------------------------------------------------------------------------------------------- aggregation

    /** The answers of the book's parts merged by concept name, relation and referenced work. */
    private void aggregate(BookId bookId, Map<String, ConceptDraft> concepts, Map<String, RelationDraft> relations,
            Map<String, ReferenceDraft> references) {
        List<String> results = jdbc.sql("SELECT result::text FROM knowledge_extraction WHERE book_id = :id AND status ="
                + " 'DONE' ORDER BY ordinal").param("id", bookId.value()).query(String.class).list();
        for (String result : results) {
            JsonNode node = json.readTree(result);
            for (JsonNode c : node.path("concepts")) {
                String name = c.path("name").asString("");
                String norm = Concepts.normalize(name);
                if (norm.isEmpty()) {
                    continue;
                }
                ConceptDraft draft = concepts.computeIfAbsent(norm, k -> new ConceptDraft(norm, name));
                if (draft.description.isBlank()) {
                    draft.description = c.path("description").asString("");
                }
                for (JsonNode m : c.path("mentions")) {
                    draft.mentions.add(new MentionDraft(UUID.fromString(m.path("chunk").asString()),
                            m.path("kind").asString("MENTIONS"), m.path("statement").asString("")));
                }
            }
            for (JsonNode r : node.path("relations")) {
                String from = r.path("from").asString("");
                String to = r.path("to").asString("");
                String type = r.path("type").asString("");
                relations.putIfAbsent(from + "|" + to + "|" + type, new RelationDraft(from, to, type,
                        UUID.fromString(r.path("chunk").asString())));
            }
            for (JsonNode r : node.path("references")) {
                String title = r.path("title").asString("");
                String key = Concepts.normalize(title);
                if (key.isEmpty()) {
                    continue;
                }
                ReferenceDraft draft = references.computeIfAbsent(key, k -> new ReferenceDraft(key, title));
                if (draft.authors.isEmpty()) {
                    List<String> authors = new ArrayList<>();
                    r.path("authors").forEach(a -> authors.add(a.asString("")));
                    draft.authors = authors;
                }
                if (draft.year == null && r.path("year").isNumber()) {
                    draft.year = r.path("year").asInt();
                }
                draft.mentions.add(new ReferenceMention(UUID.fromString(r.path("chunk").asString()),
                        r.path("quote").asString(""), r.path("start").isNumber() ? r.path("start").asInt() : null,
                        r.path("end").isNumber() ? r.path("end").asInt() : null));
            }
        }
    }
}
