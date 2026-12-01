package com.personallibrary.knowledge.internal;

import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;

import com.personallibrary.catalog.Author;
import com.personallibrary.catalog.BookService;
import com.personallibrary.knowledge.SectionSummaries;
import com.personallibrary.model.BatchGateway;
import com.personallibrary.model.CallContext;
import com.personallibrary.model.GenerationGateway;
import com.personallibrary.model.GenerationResult;
import com.personallibrary.model.ModelException;
import com.personallibrary.model.PromptCall;
import com.personallibrary.model.PromptRepository;
import com.personallibrary.processing.BookIndex;
import com.personallibrary.processing.BookIndex.ChunkText;
import com.personallibrary.processing.SectionService;
import com.personallibrary.processing.SectionTree;
import com.personallibrary.processing.Stage;
import com.personallibrary.processing.StageContext;
import com.personallibrary.processing.StageFatalException;
import com.personallibrary.processing.StageKey;
import com.personallibrary.processing.StageMemo;
import com.personallibrary.processing.StageOutcome;
import com.personallibrary.processing.StageWaitingException;
import com.personallibrary.shared.BookId;
import com.personallibrary.shared.UuidV7;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * {@code SUMMARIZE}: a summary of every leaf section with enough text, of every chapter that has subsections, and of the
 * book, each with the chunks it rests on ({@link SummaryPlan} says what is a unit).
 *
 * <ol>
 *   <li>Leaf units from their chunks ({@value #SECTION}); a section longer than {@link SummaryRules#LEAF_INPUT_CHARS} is
 *       sampled evenly and the row says how much of it the model saw.</li>
 *   <li>Chapter units from the summaries of their leaf units and the text of the sections in between
 *       ({@value #SECTION}).</li>
 *   <li>The book from the summaries of the top units ({@value #BOOK}).</li>
 * </ol>
 *
 * A summary is stored with a hash of everything its call was given (prompt version, titles, the hashes of the chunk
 * texts or of the summaries below), so a run that repeats, or runs after the chunks were made again without a change of
 * text, asks no model; a changed section asks again for that section and the chapter and book above it only. In
 * {@code BATCH} mode the leaf units go into one vendor batch and the chapter units into the next; the book's summary is
 * one call and runs online. The stage only enriches the book: it does not take part in its indexing status.
 *
 * <p>A leaf or chapter whose call gives no usable summary in {@link SummaryRules#MAX_ATTEMPTS} attempts (invalid output,
 * a refusal) is a <em>gap</em>, recorded with its reason in {@code summary_gap}; the stage still finishes: the chapter
 * above is written from the summaries it has and the text of the gap, the book likewise, and the result line names the
 * gaps. The next run asks for the gaps again and reuses everything else. A vendor that is down makes the stage wait and
 * a rejected key fails it, as for every stage; the book's own call has no gap and fails the stage.
 */
@Component
class SummarizeStage implements Stage {

    static final StageKey KEY = SectionSummaries.STAGE;
    static final String SECTION = "knowledge/summarize-section";
    static final String BOOK = "knowledge/summarize-book";
    private static final SecureRandom RANDOM = new SecureRandom();

    /** What a run did, for the summary the owner reads. */
    private static final class Run {
        int calls;
        int reused;
        int sampled;
        int leafGaps;
        int chapterGaps;
        final List<String> gapTitles = new ArrayList<>();
        /** The sections that are gaps in this run (not every row recorded for the book: a section may be none now). */
        final Set<UUID> gapIds = new LinkedHashSet<>();
    }

    /** A unit the model could not summarise, as recorded. {@code attempts} counts the failed calls of the running run. */
    private record Gap(UUID sectionId, String hash, int attempts, String reason) {
    }

    /** One summary to make: what to ask and how to read the answer. */
    private record Work(Level level, SummaryPlan.Unit unit, String hash, PromptCall call,
            Map<String, List<UUID>> supports, int given, int total) {
        String key() {
            return level + "|" + hash;
        }
    }

    private enum Level { LEAF, CHAPTER, BOOK }

    /** A stored summary, as far as the stage needs it. */
    private record Row(UUID id, String level, UUID sectionId, String hash, List<UUID> supports, String summary,
            Long generation) {
    }

    /** Everything the stage reads of the book once per run. */
    private record Inputs(BookId bookId, String title, String authors, SectionTree tree, long generation,
            Map<UUID, List<ChunkText>> chunks, SummaryPlan.Plan plan, Map<UUID, Gap> gaps) {
    }

    private final SectionService sections;
    private final BookIndex index;
    private final BookService books;
    private final GenerationGateway generation;
    private final PromptRepository prompts;
    private final JdbcClient jdbc;
    private final JsonMapper json;

    SummarizeStage(SectionService sections, BookIndex index, BookService books, GenerationGateway generation,
            PromptRepository prompts, JdbcClient jdbc, JsonMapper json) {
        this.sections = sections;
        this.index = index;
        this.books = books;
        this.generation = generation;
        this.prompts = prompts;
        this.jdbc = jdbc;
        this.json = json;
    }

    @Override
    public StageKey key() {
        return KEY;
    }

    @Override
    public Set<StageKey> after() {
        return Set.of(StageKey.CHUNK);
    }

    @Override
    public int version() {
        return SummaryRules.STAGE_VERSION;
    }

    @Override
    public boolean enrichment() {
        return true;
    }

    @Override
    public boolean requiresTextLayer() {
        return true;
    }

    /** The summaries need the text and the chunks, not the embeddings; an owner decision on a batch does not hold them back. */
    @Override
    public boolean proceedsWhileOwnerDecides() {
        return true;
    }

    @Override
    public boolean supportsBatch() {
        return true;
    }

    // ---------------------------------------------------------------------------------------------------- batch

    /** The leaf units that have no summary yet; when there are none, the chapter units; the book's call stays online. */
    @Override
    public List<BatchGateway.Work> toBatchRequests(StageContext context) {
        Inputs in = load(context.bookId());
        if (in == null || in.plan().empty()) {
            return List.of();
        }
        Map<String, Row> byHash = rowsByHash(in.bookId());
        List<Work> missing = leafWork(in, byHash);
        if (missing.isEmpty()) {
            missing = chapterWork(in, byHash);
        }
        return missing.stream().<BatchGateway.Work>map(w -> new BatchGateway.GenerationWork(w.key(), w.call())).toList();
    }

    @Override
    public void applyBatchResults(StageContext context, List<BatchGateway.Item> items) {
        Inputs in = load(context.bookId());
        if (in == null) {
            return;
        }
        Map<String, Row> byHash = rowsByHash(in.bookId());
        Map<String, Work> expected = new LinkedHashMap<>();
        leafWork(in, byHash).forEach(w -> expected.put(w.key(), w));
        chapterWork(in, byHash).forEach(w -> expected.put(w.key(), w));
        for (BatchGateway.Item item : items) {
            context.checkActive();
            Work work = expected.get(item.key());
            if (work == null) {
                continue; // asked for text that has changed since: the next round asks again
            }
            boolean answered = item.status() == BatchGateway.ItemStatus.SUCCEEDED && item.generation() != null
                    && item.generation().structuredJson() != null;
            Parsed parsed = answered ? parse(item.generation().structuredJson(), work) : null;
            if (parsed != null) {
                store(context, in, work, parsed, item.generation().callId(), item.model());
            } else if (answered || item.status() == BatchGateway.ItemStatus.INVALID
                    || item.status() == BatchGateway.ItemStatus.ERRORED) {
                // the model answered and gave no usable summary, or the vendor failed this request: that is an attempt
                // of this unit, and the unit is a gap after its attempts (an errored item that is asked again for ever
                // would keep the book from finishing); a request that was not answered at all (expired, canceled) is
                // simply asked again
                recordFailure(context, in, work, answered ? "The model returned no usable summary"
                        : item.status() == BatchGateway.ItemStatus.ERRORED
                                ? "The vendor reported an error for the request"
                                : "The model's answer did not satisfy the output schema");
            }
        }
    }

    // ---------------------------------------------------------------------------------------------------- run

    @Override
    public StageOutcome runOnline(StageContext context) {
        Inputs in = load(context.bookId());
        if (in == null) {
            return context.complete(t -> {
                clear(t, context.bookId());
                return StageOutcome.skipped("The book has no section tree for its current text");
            });
        }
        if (in.plan().empty()) {
            return context.complete(t -> {
                clear(t, context.bookId());
                return StageOutcome.skipped("No section has enough text to summarise");
            });
        }
        Run run = new Run();
        Set<UUID> used = new LinkedHashSet<>();
        Map<String, Row> byHash = rowsByHash(in.bookId());
        Map<UUID, Row> leafRows = new LinkedHashMap<>();
        for (SummaryPlan.Unit unit : in.plan().leaves()) {
            Work work = leafWork(in, unit);
            Row row = ensure(context, in, work, byHash, run);
            if (row != null) {
                leafRows.put(unit.sectionId(), row);
                used.add(row.id());
            }
        }
        Map<UUID, Row> topRows = new LinkedHashMap<>();
        for (SummaryPlan.Unit u : in.plan().leaves()) {
            if (u.top() && leafRows.containsKey(u.sectionId())) {
                topRows.put(u.sectionId(), leafRows.get(u.sectionId()));
            }
        }
        for (SummaryPlan.Unit unit : in.plan().chapters()) {
            Work work = chapterWork(in, unit, leafRows);
            Row row = ensure(context, in, work, byHash, run);
            if (row != null) {
                used.add(row.id());
                topRows.put(unit.sectionId(), row);
            }
        }
        List<SummaryPlan.Unit> tops = in.plan().tops();
        Work book = bookWork(in, tops, topRows);
        Row bookRow = ensure(context, in, book, byHash, run);
        used.add(bookRow.id());
        int leaves = in.plan().leaves().size();
        int chapters = in.plan().chapters().size();
        int doneLeaves = leaves - run.leafGaps;
        int doneChapters = chapters - run.chapterGaps;
        int gaps = run.leafGaps + run.chapterGaps;
        String text = doneLeaves + (doneLeaves == 1 ? " section" : " sections") + ", " + doneChapters
                + (doneChapters == 1 ? " chapter" : " chapters") + " and the book summarised; "
                + (run.calls == 0 ? "no model call (summaries reused)" : run.calls + " model call"
                        + (run.calls == 1 ? "" : "s") + ", " + run.reused + " summaries reused")
                + (run.sampled > 0 ? "; " + run.sampled + " long sections were sampled" : "")
                + (gaps == 0 ? "" : "; " + gaps + " of " + (leaves + chapters) + " parts could not be summarised ("
                        + gapNames(run.gapTitles, gaps) + "); the summaries above them are written without them, and"
                        + " the next run asks for them again");
        Set<UUID> gapIds = new LinkedHashSet<>(run.gapIds);
        return context.complete(t -> {
            t.update("DELETE FROM section_summary WHERE book_id = ? AND NOT (id = ANY (?))", ps -> {
                ps.setObject(1, in.bookId().value());
                ps.setArray(2, ps.getConnection().createArrayOf("uuid", used.toArray()));
            });
            // the gaps of this run stay recorded for readers (every other row, also one of a section that is no unit now, goes);
            // their attempts start again in the next run
            t.update("DELETE FROM summary_gap WHERE book_id = ? AND NOT (section_id = ANY (?))", ps -> {
                ps.setObject(1, in.bookId().value());
                ps.setArray(2, ps.getConnection().createArrayOf("uuid", gapIds.toArray()));
            });
            t.update("UPDATE summary_gap SET attempts = 0 WHERE book_id = ?", in.bookId().value());
            return StageOutcome.done(text);
        });
    }

    /**
     * The row for this work: the stored one when its hash matches (bound to the unit as it is now), else a new call.
     * A leaf or chapter whose calls give no usable summary yields null: it is a gap (see the class comment). The book's
     * call has no gap: it fails the stage.
     */
    private Row ensure(StageContext context, Inputs in, Work work, Map<String, Row> byHash, Run run) {
        Row stored = byHash.get(work.hash());
        if (stored != null) {
            run.reused++;
            bind(context, in, work, stored);
            return stored;
        }
        boolean mayGap = work.level() != Level.BOOK;
        if (mayGap && closed(in, work)) {
            countGap(run, work);
            return null;
        }
        if (context.mode() == com.personallibrary.catalog.IndexingMode.BATCH && mayGap) {
            // A book in BATCH mode never asks for batchable work online on its own. Here a unit has neither a stored
            // summary nor a request that covers it: its text or its section changed after the batch was requested.
            throw new StageWaitingException("the summary of \"" + work.unit().title() + "\" is not stored and no batch"
                    + " request covers it (the book's sections or text changed after the request); the next round"
                    + " asks for it in a batch", null);
        }
        while (true) {
            context.checkActive();
            String reason;
            try {
                GenerationResult result = vendor(() -> generation.complete(work.call()));
                run.calls++;
                Parsed parsed = parse(result.structuredJson(), work);
                if (parsed != null) {
                    if (work.given() < work.total()) {
                        run.sampled++;
                    }
                    Row row = store(context, in, work, parsed, result.callId(), result.model().model());
                    byHash.put(work.hash(), row);
                    return row;
                }
                reason = "The model returned no usable summary";
            } catch (ModelException e) {
                if (!mayGap || e.code() == null || e.code().startsWith("PROMPT_")) {
                    throw e;
                }
                run.calls++;
                reason = "The model call failed (" + e.code() + ")"; // the code only: vendor text is not stored
            }
            if (!mayGap) {
                throw new ModelException(org.springframework.http.HttpStatus.BAD_GATEWAY, "MODEL_OUTPUT_INVALID",
                        "The model returned no summary for the book");
            }
            recordFailure(context, in, work, reason);
            if (closed(in, work)) {
                countGap(run, work);
                return null;
            }
        }
    }

    private static void countGap(Run run, Work work) {
        if (work.level() == Level.LEAF) {
            run.leafGaps++;
        } else {
            run.chapterGaps++;
        }
        run.gapTitles.add(work.unit().title());
        run.gapIds.add(work.unit().sectionId());
    }

    /** The unit has used its attempts in this run (for this very input): it is a gap and is not asked for again now. */
    private static boolean closed(Inputs in, Work work) {
        Gap gap = work.unit() == null ? null : in.gaps().get(work.unit().sectionId());
        return gap != null && gap.hash().equals(work.hash()) && gap.attempts() >= SummaryRules.MAX_ATTEMPTS;
    }

    private static String gapNames(List<String> titles, int total) {
        List<String> shown = titles.stream().limit(SummaryRules.GAP_TITLES_SHOWN).map(t -> "\"" + t + "\"").toList();
        return String.join(", ", shown) + (total > shown.size() ? " and " + (total - shown.size()) + " more" : "");
    }

    /** Counts a failed attempt of the unit (a new input starts again at one) and records the gap. */
    private void recordFailure(StageContext context, Inputs in, Work work, String reason) {
        SummaryPlan.Unit u = work.unit();
        Gap before = in.gaps().get(u.sectionId());
        int attempts = before != null && before.hash().equals(work.hash()) ? before.attempts() + 1 : 1;
        context.fenced(t -> t.update("""
                INSERT INTO summary_gap (book_id, section_id, level, title, heading_path, char_start, char_end,
                    text_generation, input_hash, attempts, reason)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT (book_id, section_id) DO UPDATE SET level = EXCLUDED.level, title = EXCLUDED.title,
                    heading_path = EXCLUDED.heading_path, char_start = EXCLUDED.char_start,
                    char_end = EXCLUDED.char_end, text_generation = EXCLUDED.text_generation,
                    input_hash = EXCLUDED.input_hash, attempts = EXCLUDED.attempts, reason = EXCLUDED.reason,
                    updated_at = now()""", in.bookId().value(), u.sectionId(), work.level().name(), u.title(),
                u.headingPath(), u.charStart(), u.charEnd(), in.generation(), work.hash(), attempts, reason));
        in.gaps().put(u.sectionId(), new Gap(u.sectionId(), work.hash(), attempts, reason));
    }

    private void bind(StageContext context, Inputs in, Work work, Row stored) {
        SummaryPlan.Unit u = work.unit();
        if (stored.generation() != null && stored.generation() == in.generation()
                && java.util.Objects.equals(stored.sectionId(), u == null ? null : u.sectionId())) {
            return;
        }
        context.fenced(t -> t.update("""
                UPDATE section_summary SET section_id = ?, ordinal = ?, title = ?, heading_path = ?, char_start = ?,
                       char_end = ?, text_generation = ?, top = ?, level = ?
                WHERE id = ? AND book_id = ?""", u == null ? null : u.sectionId(), u == null ? null : u.ordinal(),
                u == null ? in.title() : u.title(), u == null ? in.title() : u.headingPath(),
                u == null ? null : u.charStart(), u == null ? null : u.charEnd(), in.generation(),
                u == null || u.top(), work.level().name(), stored.id(), in.bookId().value()));
    }

    // ---------------------------------------------------------------------------------------------------- inputs

    /** The book's sections and chunks, null when the book has no section tree of its current text. */
    private Inputs load(BookId bookId) {
        Optional<SectionTree> tree = sections.tree(bookId);
        Optional<Long> generation = index.chunkGeneration(bookId);
        if (tree.isEmpty() || generation.isEmpty()) {
            return null;
        }
        if (tree.get().textGeneration() != generation.get()) {
            throw new StageWaitingException("the book's text is being processed again; the summaries wait for it", null);
        }
        BookService.BookView view = books.view(bookId);
        Map<UUID, List<ChunkText>> chunks = new LinkedHashMap<>();
        for (ChunkText c : index.chunksOfSections(bookId, tree.get().sections().stream().map(SectionTree.Section::id)
                .toList())) {
            chunks.computeIfAbsent(c.sectionId(), k -> new ArrayList<>()).add(c);
        }
        SummaryPlan.Plan plan = SummaryPlan.of(tree.get(), chunks.values().stream().flatMap(List::stream).toList());
        String authors = String.join(", ", view.authors().stream().map(Author::displayName).toList());
        return new Inputs(bookId, view.book().identification().title(), authors.isBlank() ? "unknown" : authors, tree.get(),
                generation.get(), chunks, plan, gapsOf(bookId, generation.get()));
    }

    /** The gaps recorded for the book's current text. */
    private Map<UUID, Gap> gapsOf(BookId bookId, long generation) {
        Map<UUID, Gap> gaps = new LinkedHashMap<>();
        jdbc.sql("SELECT section_id, input_hash, attempts, reason FROM summary_gap WHERE book_id = :id AND "
                + "text_generation = :generation").param("id", bookId.value()).param("generation", generation)
                .query((rs, n) -> new Gap(rs.getObject(1, UUID.class), rs.getString(2), rs.getInt(3), rs.getString(4)))
                .list().forEach(g -> gaps.put(g.sectionId(), g));
        return gaps;
    }

    private Map<String, Row> rowsByHash(BookId bookId) {
        Map<String, Row> byHash = new LinkedHashMap<>();
        jdbc.sql("""
                SELECT id, level, section_id, input_hash, supporting_chunk_ids::text, summary, text_generation
                FROM section_summary WHERE book_id = :id ORDER BY created_at""").param("id", bookId.value())
                .query((rs, n) -> new Row(rs.getObject(1, UUID.class), rs.getString(2), rs.getObject(3, UUID.class),
                        rs.getString(4), uuids(rs.getString(5)), rs.getString(6), rs.getLong(7))).list()
                .forEach(r -> byHash.put(r.hash(), r));
        return byHash;
    }

    private static List<UUID> uuids(String array) {
        String inner = array.substring(1, array.length() - 1);
        List<UUID> ids = new ArrayList<>();
        if (!inner.isBlank()) {
            for (String id : inner.split(",")) {
                ids.add(UUID.fromString(id.strip()));
            }
        }
        return ids;
    }

    private List<Work> leafWork(Inputs in, Map<String, Row> byHash) {
        List<Work> missing = new ArrayList<>();
        for (SummaryPlan.Unit unit : in.plan().leaves()) {
            Work work = leafWork(in, unit);
            if (!byHash.containsKey(work.hash()) && !closed(in, work)) {
                missing.add(work);
            }
        }
        return missing;
    }

    /** The chapters without a summary, when every leaf unit has one; otherwise none (the leaves come first). */
    private List<Work> chapterWork(Inputs in, Map<String, Row> byHash) {
        Map<UUID, Row> leafRows = new LinkedHashMap<>();
        for (SummaryPlan.Unit unit : in.plan().leaves()) {
            Work leaf = leafWork(in, unit);
            Row row = byHash.get(leaf.hash());
            if (row == null && !closed(in, leaf)) {
                return List.of();
            }
            if (row != null) {
                leafRows.put(unit.sectionId(), row);
            }
        }
        List<Work> missing = new ArrayList<>();
        for (SummaryPlan.Unit unit : in.plan().chapters()) {
            Work work = chapterWork(in, unit, leafRows);
            if (!byHash.containsKey(work.hash()) && !closed(in, work)) {
                missing.add(work);
            }
        }
        return missing;
    }

    private Work leafWork(Inputs in, SummaryPlan.Unit unit) {
        List<ChunkText> all = chunksOf(in, unit.ownSections());
        List<ChunkText> given = sample(all, SummaryRules.LEAF_INPUT_CHARS);
        Map<String, List<UUID>> supports = new LinkedHashMap<>();
        List<Map<String, Object>> chunkVars = chunkVariables(given, supports);
        String hash = StageMemo.hash("LEAF", Integer.toString(SummaryRules.STAGE_VERSION), version(SECTION),
                unit.title(), unit.headingPath(), hashes(given), Integer.toString(all.size()));
        return new Work(Level.LEAF, unit, hash, sectionCall(in, unit, "leaf section", chunkVars, List.of(),
                SummaryRules.LEAF_WORDS), supports, given.size(), all.size());
    }

    private Work chapterWork(Inputs in, SummaryPlan.Unit unit, Map<UUID, Row> leafRows) {
        // the text of a leaf that could not be summarised joins the chapter's own text, within the same budget
        List<UUID> ownSections = new ArrayList<>(unit.ownSections());
        List<UUID> summarised = new ArrayList<>();
        for (UUID leafId : unit.leafIds()) {
            if (leafRows.containsKey(leafId)) {
                summarised.add(leafId);
            } else {
                in.plan().leaves().stream().filter(l -> l.sectionId().equals(leafId)).findFirst()
                        .ifPresent(l -> ownSections.addAll(l.ownSections()));
            }
        }
        List<ChunkText> all = chunksOf(in, ownSections);
        List<ChunkText> given = sample(all, SummaryRules.CHAPTER_OWN_CHARS);
        Map<String, List<UUID>> supports = new LinkedHashMap<>();
        List<Map<String, Object>> chunkVars = chunkVariables(given, supports);
        List<Row> below = summarised.stream().map(leafRows::get).toList();
        List<Map<String, Object>> parts = new ArrayList<>();
        int each = below.isEmpty() ? 0 : Math.min(SummaryRules.PART_CHARS,
                Math.max(300, SummaryRules.PARTS_TOTAL_CHARS / below.size()));
        for (int i = 0; i < below.size(); i++) {
            Row row = below.get(i);
            String label = "S" + (i + 1);
            supports.put(label, row.supports().stream().limit(SummaryRules.SUPPORTS_PER_PART).toList());
            Map<String, Object> part = new LinkedHashMap<>();
            part.put("label", label);
            part.put("title", titleOf(in, summarised.get(i)));
            part.put("summary", cut(row.summary(), each));
            parts.add(part);
        }
        String hash = StageMemo.hash("CHAPTER", Integer.toString(SummaryRules.STAGE_VERSION), version(SECTION),
                unit.title(), unit.headingPath(), hashes(given), String.join(",", below.stream().map(Row::hash)
                        .toList()));
        return new Work(Level.CHAPTER, unit, hash, sectionCall(in, unit, "chapter", chunkVars, parts,
                SummaryRules.CHAPTER_WORDS), supports, given.size(), all.size());
    }

    private Work bookWork(Inputs in, List<SummaryPlan.Unit> tops, Map<UUID, Row> topRows) {
        Map<String, List<UUID>> supports = new LinkedHashMap<>();
        List<Map<String, Object>> parts = new ArrayList<>();
        List<String> hashes = new ArrayList<>();
        int each = tops.isEmpty() ? 0 : Math.min(SummaryRules.BOOK_PART_CHARS,
                Math.max(300, SummaryRules.BOOK_PARTS_TOTAL_CHARS / tops.size()));
        for (int i = 0; i < tops.size(); i++) {
            SummaryPlan.Unit unit = tops.get(i);
            Row row = topRows.get(unit.sectionId());
            String label = "S" + (i + 1);
            if (row == null) {
                // a gap: the opening text of the unit stands in for its summary
                List<ChunkText> opening = sample(chunksOf(in, unit.ownSections()), each);
                supports.put(label, opening.stream().limit(SummaryRules.SUPPORTS_PER_PART).map(ChunkText::id).toList());
                parts.add(Map.of("label", label, "title", unit.title() + " (excerpt of its text; no summary could be made)",
                        "summary", cut(String.join(" ", opening.stream().map(ChunkText::text).toList()), each)));
                hashes.add(unit.title() + "=gap:" + hashes(opening));
                continue;
            }
            supports.put(label, row.supports().stream().limit(SummaryRules.SUPPORTS_PER_PART).toList());
            parts.add(Map.of("label", label, "title", unit.title(), "summary", cut(row.summary(), each)));
            hashes.add(unit.title() + "=" + row.hash());
        }
        String hash = StageMemo.hash("BOOK", Integer.toString(SummaryRules.STAGE_VERSION), version(BOOK), in.title(),
                in.authors(), String.join(",", hashes));
        Map<String, Object> variables = new LinkedHashMap<>();
        variables.put("boundary", boundary(in.title() + parts));
        variables.put("bookTitle", in.title());
        variables.put("authors", in.authors());
        variables.put("parts", parts);
        variables.put("maxWords", SummaryRules.BOOK_WORDS);
        return new Work(Level.BOOK, null, hash, PromptCall.of(BOOK, variables,
                CallContext.of("SUMMARIZE_BOOK").forBook(in.bookId().value())), supports, 0, 0);
    }

    private PromptCall sectionCall(Inputs in, SummaryPlan.Unit unit, String level, List<Map<String, Object>> chunks,
            List<Map<String, Object>> parts, int words) {
        Map<String, Object> variables = new LinkedHashMap<>();
        variables.put("boundary", boundary(unit.title() + chunks + parts));
        variables.put("bookTitle", in.title());
        variables.put("authors", in.authors());
        variables.put("sectionTitle", unit.title());
        variables.put("headingPath", unit.headingPath());
        variables.put("level", level);
        variables.put("chunks", chunks);
        variables.put("parts", parts);
        variables.put("maxWords", words);
        return PromptCall.of(SECTION, variables, CallContext.of("SUMMARIZE_SECTION").forBook(in.bookId().value()));
    }

    private List<ChunkText> chunksOf(Inputs in, List<UUID> sectionIds) {
        List<ChunkText> all = new ArrayList<>();
        for (UUID id : sectionIds) {
            all.addAll(in.chunks().getOrDefault(id, List.of()));
        }
        all.sort(java.util.Comparator.comparingInt(ChunkText::ordinal));
        return all;
    }

    /** At most {@code maxChars} of chunk text: all of it, or chunks evenly spread over the section. */
    static List<ChunkText> sample(List<ChunkText> chunks, int maxChars) {
        int total = chunks.stream().mapToInt(c -> c.text().length()).sum();
        if (total <= maxChars || chunks.size() <= 1) {
            return chunks;
        }
        int average = Math.max(1, total / chunks.size());
        int take = Math.max(1, Math.min(chunks.size(), maxChars / average));
        List<ChunkText> picked = new ArrayList<>();
        for (int i = 0; i < take; i++) {
            picked.add(chunks.get((int) ((long) i * chunks.size() / take)));
        }
        return picked;
    }

    private static List<Map<String, Object>> chunkVariables(List<ChunkText> chunks, Map<String, List<UUID>> supports) {
        List<Map<String, Object>> variables = new ArrayList<>();
        for (int i = 0; i < chunks.size(); i++) {
            String label = "C" + (i + 1);
            supports.put(label, List.of(chunks.get(i).id()));
            variables.add(Map.of("label", label, "text", chunks.get(i).text()));
        }
        return variables;
    }

    private static String hashes(List<ChunkText> chunks) {
        return String.join(",", chunks.stream().map(ChunkText::textHash).toList());
    }

    private String titleOf(Inputs in, UUID sectionId) {
        return in.tree().sections().stream().filter(s -> s.id().equals(sectionId)).map(SectionTree.Section::title)
                .findFirst().orElse("");
    }

    private String version(String promptId) {
        return Integer.toString(prompts.get(promptId).version());
    }

    private static String cut(String text, int max) {
        return text.length() <= max ? text : text.substring(0, Math.max(0, max - 1)).stripTrailing() + "…";
    }

    // ---------------------------------------------------------------------------------------------------- answers

    /** @param supports the chunk ids the model named, resolved from its labels, at most {@link SummaryRules#MAX_SUPPORTS} */
    private record Parsed(String summary, List<UUID> supports) {
    }

    /** The summary and the chunks it names; null when the model gave no summary. Labels it invented are dropped. */
    private Parsed parse(String structuredJson, Work work) {
        JsonNode node = json.readTree(structuredJson);
        // the summary states what the part says, not what the model was given (see SummaryPreamble)
        String summary = com.personallibrary.shared.SummaryPreamble.strip(node.path("summary").asString("").strip()).strip();
        if (summary.isEmpty()) {
            return null;
        }
        List<UUID> supports = new ArrayList<>();
        for (JsonNode label : node.path("supports")) {
            for (UUID id : work.supports().getOrDefault(label.asString("").strip().toUpperCase(java.util.Locale.ROOT),
                    List.of())) {
                if (!supports.contains(id) && supports.size() < SummaryRules.MAX_SUPPORTS) {
                    supports.add(id);
                }
            }
        }
        return new Parsed(summary.length() > SummaryRules.MAX_SUMMARY_CHARS ? cut(summary, SummaryRules.MAX_SUMMARY_CHARS) : summary,
                supports);
    }

    private Row store(StageContext context, Inputs in, Work work, Parsed parsed, UUID callId, String model) {
        UUID id = UuidV7.generate();
        SummaryPlan.Unit u = work.unit();
        Row row = new Row(id, work.level().name(), u == null ? null : u.sectionId(), work.hash(), parsed.supports(),
                parsed.summary(), in.generation());
        context.fenced(t -> {
            write(t, in, work, row, callId, model);
            if (u != null) {
                t.update("DELETE FROM summary_gap WHERE book_id = ? AND section_id = ?", in.bookId().value(),
                        u.sectionId());
            }
            return null;
        });
        if (u != null) {
            in.gaps().remove(u.sectionId());
        }
        return row;
    }

    private static void write(JdbcTemplate t, Inputs in, Work work, Row row, UUID callId, String model) {
        SummaryPlan.Unit u = work.unit();
        String conflict = u == null ? "ON CONFLICT (book_id) WHERE level = 'BOOK' "
                : "ON CONFLICT (book_id, section_id) WHERE section_id IS NOT NULL ";
        t.update("""
                INSERT INTO section_summary (id, book_id, level, top, section_id, ordinal, title, heading_path,
                    char_start, char_end, text_generation, summary, supporting_chunk_ids, chunks_given, chunks_total,
                    input_hash, llm_call_id, model)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """ + conflict + """
                 DO UPDATE SET id = EXCLUDED.id, level = EXCLUDED.level, top = EXCLUDED.top,
                    ordinal = EXCLUDED.ordinal, title = EXCLUDED.title, heading_path = EXCLUDED.heading_path,
                    char_start = EXCLUDED.char_start, char_end = EXCLUDED.char_end,
                    text_generation = EXCLUDED.text_generation, summary = EXCLUDED.summary,
                    supporting_chunk_ids = EXCLUDED.supporting_chunk_ids, chunks_given = EXCLUDED.chunks_given,
                    chunks_total = EXCLUDED.chunks_total, input_hash = EXCLUDED.input_hash,
                    llm_call_id = EXCLUDED.llm_call_id, model = EXCLUDED.model, created_at = now()""",
                row.id(), in.bookId().value(), work.level().name(), u == null || u.top(), row.sectionId(),
                u == null ? null : u.ordinal(), u == null ? in.title() : u.title(),
                u == null ? in.title() : u.headingPath(), u == null ? null : u.charStart(),
                u == null ? null : u.charEnd(), in.generation(), row.summary(),
                row.supports().toArray(new UUID[0]), work.given(), work.total(), work.hash(), callId, model);
    }

    private static void clear(JdbcTemplate t, BookId bookId) {
        t.update("DELETE FROM section_summary WHERE book_id = ?", bookId.value());
    }

    // ---------------------------------------------------------------------------------------------------- plumbing

    private static String boundary(String text) {
        while (true) {
            byte[] bytes = new byte[12];
            RANDOM.nextBytes(bytes);
            String candidate = "data-" + HexFormat.of().formatHex(bytes);
            if (text == null || !text.contains(candidate)) {
                return candidate;
            }
        }
    }

    /** A rejected key fails the stage at once, a service that is down makes it wait, anything else is a failed attempt. */
    private <T> T vendor(Supplier<T> call) {
        try {
            return call.get();
        } catch (ModelException e) {
            switch (e.code()) {
                case "VENDOR_AUTH_FAILED" -> throw new StageFatalException("A model vendor rejected the API key while"
                        + " summarising the book. Fix the key and press Retry.", e);
                case "VENDOR_RATE_LIMITED", "MODEL_VENDOR_UNAVAILABLE", "MODEL_CALL_FAILED", "MODEL_CALL_TIMEOUT" ->
                        throw new StageWaitingException("the model service is not answering (" + e.getMessage() + ")",
                                e);
                default -> throw e;
            }
        }
    }
}
