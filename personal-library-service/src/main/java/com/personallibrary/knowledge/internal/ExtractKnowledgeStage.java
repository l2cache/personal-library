package com.personallibrary.knowledge.internal;

import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.personallibrary.catalog.Author;
import com.personallibrary.catalog.BookService;
import com.personallibrary.catalog.IndexingMode;
import com.personallibrary.knowledge.KnowledgeStages;
import com.personallibrary.knowledge.internal.ExtractionPlan.Part;
import com.personallibrary.model.BatchGateway;
import com.personallibrary.model.CallContext;
import com.personallibrary.model.GenerationGateway;
import com.personallibrary.model.GenerationResult;
import com.personallibrary.model.ModelException;
import com.personallibrary.model.PromptCall;
import com.personallibrary.model.PromptRepository;
import com.personallibrary.processing.BookIndex;
import com.personallibrary.processing.BookIndex.PlacedChunk;
import com.personallibrary.processing.Stage;
import com.personallibrary.processing.StageContext;
import com.personallibrary.processing.StageKey;
import com.personallibrary.processing.StageMemo;
import com.personallibrary.processing.StageOutcome;
import com.personallibrary.processing.StageWaitingException;
import com.personallibrary.shared.BookId;
import com.personallibrary.shared.TextFolding;
import com.personallibrary.shared.UuidV7;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import com.personallibrary.shared.SafeText;

/**
 * {@code EXTRACT_KNOWLEDGE}: reads the book's own text part by part ({@link ExtractionPlan}) and records, for every
 * part, the concepts it is about with the places where the author speaks of them and what the author says there, the
 * relations the text states between them, and the works the author refers to with the words that name them. One call per
 * part ({@value #PROMPT}); mention kind and relation type are part of that one reading. The answer is checked before it is
 * stored: a label that is not in the request, a concept without a place and a relation between names that are no
 * concepts of the answer are dropped, and every place is kept as a chunk id with a position inside the chunk's own text,
 * so it stays valid when the book text is extracted again without a change of that chunk.
 *
 * <p>The cost of a book is bounded: at most {@link KnowledgeProperties#getMaxParts} parts of about
 * {@link KnowledgeRules#PART_CHARS} characters are read; a longer book is read at parts spread evenly over it and the
 * others are recorded as skipped. A part whose calls give no usable answer in {@link KnowledgeRules#MAX_ATTEMPTS}
 * attempts is a <em>gap</em>: recorded with the reason, and the stage still finishes; the next run asks for the gaps
 * again. Each answer is stored with the hash of everything its call was given, so a run that repeats, and a run after the
 * chunks were made again without a change of text, asks no model. In {@code BATCH} mode the parts without an answer go
 * into one vendor batch. The stage only enriches the book: it does not take part in its indexing status.
 */
@Component
class ExtractKnowledgeStage implements Stage {

    static final StageKey KEY = KnowledgeStages.EXTRACT;
    static final String PROMPT = "knowledge/extract-knowledge";
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final Set<String> KINDS = Set.of("DEFINES", "EXPLAINS", "APPLIES", "CRITIQUES", "MENTIONS");
    private static final Set<String> RELATIONS = Set.of("PREREQUISITE_OF", "ALTERNATIVE_TO", "PART_OF",
            "CONTRASTS_WITH");

    /** What a run did, for the result line. */
    private static final class Run {
        int calls;
        int reused;
        final List<String> gapTitles = new ArrayList<>();
        final Set<String> gapHashes = new LinkedHashSet<>();
        /** Gaps whose model call failed (a vendor error); the other gaps are answers that were not usable. */
        int vendorGaps;
    }

    /** A stored row, as far as the stage needs it. */
    private record Row(UUID id, String status, int attempts, String hash, String reason) {
    }

    /** One part to read: the part (outline chunks, no text) and the hash of everything its call is given. */
    private record Work(Part part, String hash) {
    }

    /** What to ask for a part and how to find the chunk of a label; holds the text of the part's chunks. */
    private record Request(PromptCall call, Map<String, PlacedChunk> labels) {
    }

    private record Inputs(BookId bookId, String title, String authors, long generation, List<Part> parts) {
    }

    private final BookIndex index;
    private final BookService books;
    private final GenerationGateway generation;
    private final PromptRepository prompts;
    private final JdbcClient jdbc;
    private final JsonMapper json;
    private final KnowledgeProperties properties;

    ExtractKnowledgeStage(BookIndex index, BookService books, GenerationGateway generation, PromptRepository prompts,
            JdbcClient jdbc, JsonMapper json, KnowledgeProperties properties) {
        this.properties = properties;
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

    /**
     * The reading follows the book's embedding: the book becomes usable for questions first, and the enrichment does not
     * compete with it for the vendor. A failed or waiting embedding does not hold the reading back.
     */
    @Override
    public Set<StageKey> softAfter() {
        return Set.of(StageKey.EMBED);
    }

    @Override
    public int version() {
        return KnowledgeRules.EXTRACT_VERSION;
    }

    /**
     * A book that was read partly (parts recorded as over the limit) is outdated when the limit now allows more parts than
     * were read: the next run reads the parts that have no answer yet and reuses the others by their input hash. A book
     * with no part over the limit, or whose reading already holds as many parts as the limit allows, is not.
     */
    @Override
    public boolean outdated(BookId bookId) {
        int[] counts = jdbc.sql("""
                SELECT count(*) FILTER (WHERE status = 'SKIPPED' AND reason LIKE :prefix || '%')::int,
                       count(*) FILTER (WHERE status <> 'SKIPPED')::int
                FROM knowledge_extraction WHERE book_id = :book""").param("prefix", KnowledgeRules.OVER_LIMIT_PREFIX)
                .param("book", bookId.value()).query((rs, n) -> new int[] {rs.getInt(1), rs.getInt(2)}).single();
        return counts[0] > 0 && properties.getMaxParts() > counts[1];
    }

    @Override
    public boolean enrichment() {
        return true;
    }

    @Override
    public boolean requiresTextLayer() {
        return true;
    }

    /** The reading needs the text and the chunks, not the embeddings; an owner decision on a batch does not hold it back. */
    @Override
    public boolean proceedsWhileOwnerDecides() {
        return true;
    }

    @Override
    public boolean supportsBatch() {
        return true;
    }

    // ---------------------------------------------------------------------------------------------------- batch

    @Override
    public List<BatchGateway.Work> toBatchRequests(StageContext context) {
        Inputs in = load(context.bookId());
        if (in == null) {
            return List.of();
        }
        Map<String, Row> rows = rows(in.bookId());
        List<BatchGateway.Work> work = new ArrayList<>();
        for (Part part : in.parts()) {
            if (!part.read()) {
                continue;
            }
            Work w = work(in, part);
            if (!done(rows, w) && !closed(rows, w)) {
                work.add(new BatchGateway.GenerationWork(w.hash(), request(in, w).call()));
            }
        }
        return work;
    }

    @Override
    public void applyBatchResults(StageContext context, List<BatchGateway.Item> items) {
        Inputs in = load(context.bookId());
        if (in == null) {
            return;
        }
        Map<String, Row> rows = rows(in.bookId());
        Map<String, Work> expected = new LinkedHashMap<>();
        for (Part part : in.parts()) {
            if (part.read()) {
                Work w = work(in, part);
                expected.put(w.hash(), w);
            }
        }
        for (BatchGateway.Item item : items) {
            context.checkActive();
            Work w = expected.get(item.key());
            if (w == null) {
                continue; // asked for text that has changed since: the next round asks again
            }
            boolean answered = item.status() == BatchGateway.ItemStatus.SUCCEEDED && item.generation() != null
                    && item.generation().structuredJson() != null;
            String result = answered ? parse(item.generation().structuredJson(), request(in, w).labels()) : null;
            if (result != null) {
                store(context, in, w, result, item.generation().callId(), item.model());
            } else if (answered || item.status() == BatchGateway.ItemStatus.INVALID
                    || item.status() == BatchGateway.ItemStatus.ERRORED) {
                recordFailure(context, in, w, rows, answered ? "The model returned no usable answer"
                        : item.status() == BatchGateway.ItemStatus.ERRORED
                                ? VENDOR_ERROR + " for the request"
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
                t.update("DELETE FROM knowledge_extraction WHERE book_id = ?", context.bookId().value());
                return StageOutcome.skipped("The book has no text of its own to read");
            });
        }
        Run run = new Run();
        Map<String, Row> rows = rows(in.bookId());
        Set<String> keep = new LinkedHashSet<>();
        int read = 0;
        int skippedSmall = 0;
        int skippedLimit = 0;
        for (Part part : in.parts()) {
            if (!part.read()) {
                if (part.skip() == ExtractionPlan.Skip.TOO_SMALL) {
                    skippedSmall++;
                } else {
                    skippedLimit++;
                }
                continue;
            }
            Work w = work(in, part);
            keep.add(w.hash());
            if (ensure(context, in, w, rows, run)) {
                read++;
            }
        }
        int gaps = run.gapHashes.size();
        int parts = (int) in.parts().stream().filter(Part::read).count();
        String text = read + " of " + parts + (parts == 1 ? " part" : " parts") + " read; "
                + (run.calls == 0 ? "no model call (answers reused)" : run.calls + " model call"
                        + (run.calls == 1 ? "" : "s") + ", " + run.reused + " answers reused")
                + (skippedLimit == 0 ? "" : "; " + skippedLimit + " parts skipped (over the limit of "
                        + properties.getMaxParts() + " parts a book; the others are spread over the book)")
                + (skippedSmall == 0 ? "" : "; " + skippedSmall + " small parts not read")
                + (gaps == 0 ? "" : "; " + gaps + " parts could not be read (" + gapNames(run.gapTitles, gaps)
                        + "), " + (run.vendorGaps == 0 ? "a retry asks for them again" : run.vendorGaps
                                + " because the model call failed: the stage is run again"));
        String degraded = run.vendorGaps == 0 ? null : run.vendorGaps + (run.vendorGaps == 1 ? " part" : " parts")
                + " could not be read because the model call failed";
        return context.complete(t -> {
            writeSkipped(t, in);
            t.update("DELETE FROM knowledge_extraction WHERE book_id = ? AND status <> 'SKIPPED' AND NOT"
                    + " (input_hash = ANY (?))", ps -> {
                        ps.setObject(1, in.bookId().value());
                        ps.setArray(2, ps.getConnection().createArrayOf("text", keep.toArray()));
                    });
            t.update("UPDATE knowledge_extraction SET attempts = 0 WHERE book_id = ?", in.bookId().value());
            return degraded == null ? StageOutcome.done(text) : StageOutcome.degraded(text, degraded);
        });
    }

    /** True when the part has an answer now (stored or new); false when it is a gap. */
    private boolean ensure(StageContext context, Inputs in, Work work, Map<String, Row> rows, Run run) {
        Row stored = rows.get(work.hash());
        if (done(rows, work)) {
            run.reused++;
            bind(context, in, work);
            return true;
        }
        if (closed(rows, work)) {
            countGap(run, work, rows);
            return false;
        }
        if (context.mode() == IndexingMode.BATCH) {
            throw new StageWaitingException("the part \"" + work.part().title() + "\" has no stored answer and no batch"
                    + " request covers it (the text changed after the request); the next round asks for it in a batch",
                    null);
        }
        Request request = request(in, work); // the text of this part only; freed when the part is done
        while (true) {
            context.checkActive();
            String reason;
            try {
                GenerationResult result = StageVendor.call("reading the book",
                        () -> generation.complete(request.call()));
                run.calls++;
                String parsed = parse(result.structuredJson(), request.labels());
                if (parsed != null) {
                    store(context, in, work, parsed, result.callId(), result.model().model());
                    return true;
                }
                reason = "The model returned no usable answer";
            } catch (ModelException e) {
                if (e.code() == null || e.code().startsWith("PROMPT_")) {
                    throw e;
                }
                run.calls++;
                // the code only: vendor text is not stored. An answer that broke the schema is an answer the model gave
                // (a final gap); anything else is a call that failed (the stage is run again)
                reason = "MODEL_OUTPUT_INVALID".equals(e.code()) ? "The model's answer did not satisfy the output schema"
                        : VENDOR_FAILURE + " (" + e.code() + ")";
            }
            recordFailure(context, in, work, rows, reason);
            if (closed(rows, work)) {
                countGap(run, work, rows);
                return false;
            }
        }
    }

    private static void countGap(Run run, Work work, Map<String, Row> rows) {
        run.gapTitles.add(work.part().title());
        if (run.gapHashes.add(work.hash()) && vendorFailure(rows.get(work.hash()))) {
            run.vendorGaps++;
        }
    }

    private static boolean done(Map<String, Row> rows, Work work) {
        Row row = rows.get(work.hash());
        return row != null && "DONE".equals(row.status());
    }

    /** The part has used its attempts in this run (for this very input): it is a gap and is not asked for again now. */
    private static boolean closed(Map<String, Row> rows, Work work) {
        Row row = rows.get(work.hash());
        return row != null && "GAP".equals(row.status()) && row.attempts() >= KnowledgeRules.MAX_ATTEMPTS;
    }

    /** Why the part has no answer: the model call failed, as against an answer that could not be used. */
    private static final String VENDOR_FAILURE = "The model call failed";
    private static final String VENDOR_ERROR = "The vendor reported an error";

    private static boolean vendorFailure(Row row) {
        return row != null && row.reason() != null
                && (row.reason().startsWith(VENDOR_FAILURE) || row.reason().startsWith(VENDOR_ERROR));
    }

    private static String gapNames(List<String> titles, int total) {
        List<String> shown = titles.stream().limit(KnowledgeRules.GAP_TITLES_SHOWN).map(t -> "\"" + t + "\"").toList();
        return String.join(", ", shown) + (total > shown.size() ? " and " + (total - shown.size()) + " more" : "");
    }

    // ---------------------------------------------------------------------------------------------------- storage

    /** Counts a failed attempt of the part and records the gap. */
    private void recordFailure(StageContext context, Inputs in, Work work, Map<String, Row> rows, String reason) {
        Row before = rows.get(work.hash());
        int attempts = before == null ? 1 : before.attempts() + 1;
        Part p = work.part();
        UUID id = before == null ? UuidV7.generate() : before.id();
        context.fenced(t -> t.update("""
                INSERT INTO knowledge_extraction (id, book_id, ordinal, status, reason, title, heading_path,
                    first_chunk_ordinal, last_chunk_ordinal, chunk_count, chars, text_generation, input_hash, attempts)
                VALUES (?, ?, ?, 'GAP', ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT (book_id, input_hash) DO UPDATE SET status = 'GAP', reason = EXCLUDED.reason,
                    attempts = EXCLUDED.attempts, ordinal = EXCLUDED.ordinal, title = EXCLUDED.title,
                    heading_path = EXCLUDED.heading_path, text_generation = EXCLUDED.text_generation,
                    result = NULL, updated_at = now()""", id, in.bookId().value(), p.ordinal(), reason, p.title(),
                p.headingPath(), p.firstChunkOrdinal(), p.lastChunkOrdinal(), p.chunks().size(), p.chars(),
                in.generation(), work.hash(), attempts));
        rows.put(work.hash(), new Row(id, "GAP", attempts, work.hash(), reason));
    }

    private void store(StageContext context, Inputs in, Work work, String result, UUID callId, String model) {
        Part p = work.part();
        context.fenced(t -> t.update("""
                INSERT INTO knowledge_extraction (id, book_id, ordinal, status, title, heading_path,
                    first_chunk_ordinal, last_chunk_ordinal, chunk_count, chars, text_generation, input_hash, attempts,
                    result, llm_call_id, model)
                VALUES (?, ?, ?, 'DONE', ?, ?, ?, ?, ?, ?, ?, ?, 0, CAST(? AS jsonb), ?, ?)
                ON CONFLICT (book_id, input_hash) DO UPDATE SET status = 'DONE', reason = NULL, attempts = 0,
                    ordinal = EXCLUDED.ordinal, title = EXCLUDED.title, heading_path = EXCLUDED.heading_path,
                    first_chunk_ordinal = EXCLUDED.first_chunk_ordinal, last_chunk_ordinal = EXCLUDED.last_chunk_ordinal,
                    chunk_count = EXCLUDED.chunk_count, chars = EXCLUDED.chars,
                    text_generation = EXCLUDED.text_generation, result = EXCLUDED.result,
                    llm_call_id = EXCLUDED.llm_call_id, model = EXCLUDED.model, updated_at = now()""", UuidV7.generate(),
                in.bookId().value(), p.ordinal(), p.title(), p.headingPath(), p.firstChunkOrdinal(),
                p.lastChunkOrdinal(), p.chunks().size(), p.chars(), in.generation(), work.hash(), result, callId,
                model));
    }

    /** An answer that is stored for this very input is bound to the part as it is now (position, generation). */
    private void bind(StageContext context, Inputs in, Work work) {
        Part p = work.part();
        context.fenced(t -> t.update("""
                UPDATE knowledge_extraction SET ordinal = ?, title = ?, heading_path = ?, first_chunk_ordinal = ?,
                       last_chunk_ordinal = ?, text_generation = ?
                WHERE book_id = ? AND input_hash = ? AND (ordinal, title, heading_path, first_chunk_ordinal,
                       last_chunk_ordinal, text_generation) IS DISTINCT FROM (?, ?, ?, ?, ?, ?)""", p.ordinal(),
                p.title(), p.headingPath(), p.firstChunkOrdinal(), p.lastChunkOrdinal(), in.generation(),
                in.bookId().value(), work.hash(), p.ordinal(), p.title(), p.headingPath(), p.firstChunkOrdinal(),
                p.lastChunkOrdinal(), in.generation()));
    }

    /** The parts that are not read, recorded with the reason (replacing what an earlier run recorded). */
    private static void writeSkipped(JdbcTemplate t, Inputs in) {
        t.update("DELETE FROM knowledge_extraction WHERE book_id = ? AND status = 'SKIPPED'", in.bookId().value());
        for (Part p : in.parts()) {
            if (p.read()) {
                continue;
            }
            String reason = p.skip() == ExtractionPlan.Skip.TOO_SMALL
                    ? "Too little text to read on its own (" + p.chars() + " characters)"
                    : KnowledgeRules.OVER_LIMIT_REASON;
            t.update("""
                    INSERT INTO knowledge_extraction (id, book_id, ordinal, status, reason, title, heading_path,
                        first_chunk_ordinal, last_chunk_ordinal, chunk_count, chars, text_generation, input_hash)
                    VALUES (?, ?, ?, 'SKIPPED', ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    ON CONFLICT (book_id, input_hash) DO NOTHING""", UuidV7.generate(), in.bookId().value(),
                    p.ordinal(), reason, p.title(), p.headingPath(), p.firstChunkOrdinal(), p.lastChunkOrdinal(),
                    p.chunks().size(), p.chars(), in.generation(), StageMemo.hash("SKIPPED",
                            Integer.toString(p.ordinal()), hashes(p.chunks())));
        }
    }

    private Map<String, Row> rows(BookId bookId) {
        Map<String, Row> rows = new LinkedHashMap<>();
        jdbc.sql("SELECT id, status, attempts, input_hash, reason FROM knowledge_extraction WHERE book_id = :id"
                + " AND status <> 'SKIPPED'").param("id", bookId.value())
                .query((rs, n) -> new Row(rs.getObject(1, UUID.class), rs.getString(2), rs.getInt(3), rs.getString(4),
                        rs.getString(5))).list().forEach(r -> rows.put(r.hash(), r));
        return rows;
    }

    // ---------------------------------------------------------------------------------------------------- inputs

    /**
     * The book's parts, null when it has no text of its own in chunks. The plan is made from the outline of the chunks
     * and the length of each chunk's text, so no chunk text is in memory; {@link #request} reads the text of one part.
     */
    private Inputs load(BookId bookId) {
        List<BookIndex.SizedChunk> chunks = index.contentOutlineSized(bookId);
        java.util.Optional<Long> generation = index.chunkGeneration(bookId);
        if (chunks.isEmpty() || generation.isEmpty()) {
            return null;
        }
        BookService.BookView view = books.view(bookId);
        String authors = String.join(", ", view.authors().stream().map(Author::displayName).toList());
        return new Inputs(bookId, view.book().identification().title(), authors.isBlank() ? "unknown" : authors,
                generation.get(), ExtractionPlan.ofSized(chunks, properties.getMaxParts()));
    }

    /** The part and its input hash, from the outline alone (no chunk text is read). */
    private Work work(Inputs in, Part part) {
        return new Work(part, StageMemo.hash("PART", Integer.toString(KnowledgeRules.EXTRACT_VERSION),
                Integer.toString(prompts.get(PROMPT).version()), in.title(), in.authors(), part.title(),
                part.headingPath(), hashes(part.chunks())));
    }

    /**
     * The call for a part: reads the text of the part's chunks (about {@link KnowledgeRules#PART_CHARS} characters), the
     * only chunk text in memory while the part is handled.
     */
    private Request request(Inputs in, Work work) {
        Part part = work.part();
        List<PlacedChunk> texts = index.chunksByIds(in.bookId(), part.chunks().stream().map(PlacedChunk::id).toList());
        if (texts.size() != part.chunks().size()) {
            throw new IllegalStateException("The chunks of the part \"" + part.title() + "\" changed while the stage ran");
        }
        Map<String, PlacedChunk> labels = new LinkedHashMap<>();
        List<Map<String, Object>> chunkVars = new ArrayList<>();
        for (int i = 0; i < texts.size(); i++) {
            String label = "C" + (i + 1);
            labels.put(label, texts.get(i));
            chunkVars.add(Map.of("label", label, "text", texts.get(i).text()));
        }
        Map<String, Object> variables = new LinkedHashMap<>();
        variables.put("boundary", boundary(part.title() + chunkVars));
        variables.put("bookTitle", in.title());
        variables.put("authors", in.authors());
        variables.put("partTitle", part.title());
        variables.put("headingPath", part.headingPath());
        variables.put("chunks", chunkVars);
        variables.put("maxConcepts", KnowledgeRules.MAX_CONCEPTS_PER_PART);
        variables.put("maxReferences", KnowledgeRules.MAX_REFERENCES_PER_PART);
        return new Request(PromptCall.of(PROMPT, variables,
                CallContext.of("EXTRACT_KNOWLEDGE").forBook(in.bookId().value())), labels);
    }

    private static String hashes(List<PlacedChunk> chunks) {
        return String.join(",", chunks.stream().map(PlacedChunk::textHash).toList());
    }

    // ---------------------------------------------------------------------------------------------------- answers

    /**
     * The answer checked and reduced to what the stage keeps, as the JSON that is stored; null when the model's answer
     * cannot be read at all. Every place is a chunk id (resolved from its label) and, for a reference, the position of the
     * quote inside the chunk's own text in code points (null when the quote is not in the chunk).
     */
    String parse(String structuredJson, Map<String, PlacedChunk> labels) {
        JsonNode node;
        try {
            node = json.readTree(structuredJson);
        } catch (RuntimeException e) {
            return null;
        }
        if (node == null || !node.path("concepts").isArray() || !node.path("relations").isArray()
                || !node.path("references").isArray()) {
            return null; // the schema says three lists; an answer without them is not an answer
        }
        Map<String, Object> result = new LinkedHashMap<>();
        List<Map<String, Object>> concepts = new ArrayList<>();
        Set<String> names = new LinkedHashSet<>();
        for (JsonNode c : node.path("concepts")) {
            String name = cut(TextFolding.display(c.path("name").asString("")), KnowledgeRules.NAME_CHARS);
            String key = Concepts.normalize(name);
            if (key.isEmpty() || names.contains(key) || concepts.size() >= KnowledgeRules.MAX_CONCEPTS_PER_PART) {
                continue; // beyond the cap a name stays unknown, so no relation can name a concept that is not recorded
            }
            List<Map<String, Object>> mentions = new ArrayList<>();
            Set<String> seen = new LinkedHashSet<>();
            for (JsonNode m : c.path("mentions")) {
                PlacedChunk chunk = labels.get(label(m.path("label").asString("")));
                String statement = cut(TextFolding.display(m.path("statement").asString("")),
                        KnowledgeRules.STATEMENT_CHARS);
                String kind = m.path("kind").asString("").toUpperCase(Locale.ROOT);
                if (chunk == null || statement.isEmpty() || !KINDS.contains(kind)
                        || !seen.add(chunk.id() + "|" + kind)
                        || mentions.size() >= KnowledgeRules.MAX_MENTIONS_PER_CONCEPT) {
                    continue;
                }
                mentions.add(Map.of("chunk", chunk.id().toString(), "kind", kind, "statement", statement));
            }
            if (mentions.isEmpty()) {
                continue; // a concept with no place in the text is not recorded
            }
            names.add(key);
            concepts.add(Map.of("name", name, "description",
                    cut(TextFolding.display(c.path("description").asString("")), KnowledgeRules.DESCRIPTION_CHARS),
                    "mentions", mentions));
        }
        List<Map<String, Object>> relations = new ArrayList<>();
        Set<String> relationKeys = new LinkedHashSet<>();
        for (JsonNode r : node.path("relations")) {
            String from = Concepts.normalize(r.path("from").asString(""));
            String to = Concepts.normalize(r.path("to").asString(""));
            String type = r.path("type").asString("").toUpperCase(Locale.ROOT);
            PlacedChunk chunk = labels.get(label(r.path("label").asString("")));
            if (!names.contains(from) || !names.contains(to) || from.equals(to) || !RELATIONS.contains(type)
                    || !relationKeys.add(from + "|" + to + "|" + type)
                    || relations.size() >= KnowledgeRules.MAX_RELATIONS_PER_PART) {
                continue;
            }
            String evidence = chunk != null ? chunk.id().toString() : firstChunkOf(concepts, from);
            if (evidence == null) {
                relationKeys.remove(from + "|" + to + "|" + type);
                continue; // a relation without a place in the text is not recorded
            }
            relations.add(Map.of("from", from, "to", to, "type", type, "chunk", evidence));
        }
        List<Map<String, Object>> references = new ArrayList<>();
        Set<String> referenceKeys = new LinkedHashSet<>();
        for (JsonNode r : node.path("references")) {
            String title = cut(TextFolding.display(r.path("title").asString("")), KnowledgeRules.NAME_CHARS * 2);
            PlacedChunk chunk = labels.get(label(r.path("label").asString("")));
            String quote = cut(TextFolding.display(r.path("quote").asString("")), KnowledgeRules.QUOTE_CHARS);
            if (title.isEmpty() || chunk == null || !referenceKeys.add(Concepts.normalize(title) + "|" + chunk.id())
                    || references.size() >= KnowledgeRules.MAX_REFERENCES_PER_PART) {
                continue;
            }
            List<String> authors = new ArrayList<>();
            for (JsonNode a : r.path("authors")) {
                String author = TextFolding.display(a.asString(""));
                if (!author.isEmpty() && authors.size() < 6) {
                    authors.add(cut(author, 100));
                }
            }
            Map<String, Object> reference = new LinkedHashMap<>();
            reference.put("title", title);
            reference.put("authors", authors);
            reference.put("year", r.path("year").isNumber() && r.path("year").asInt() > 0 ? r.path("year").asInt()
                    : null);
            reference.put("chunk", chunk.id().toString());
            reference.put("quote", quote);
            int[] span = quote.isEmpty() ? null : find(chunk.text(), quote);
            reference.put("start", span == null ? null : span[0]);
            reference.put("end", span == null ? null : span[1]);
            references.add(reference);
        }
        result.put("concepts", concepts);
        result.put("relations", relations);
        result.put("references", references);
        return json.writeValueAsString(result);
    }

    @SuppressWarnings("unchecked")
    /** The chunk of the first mention of the concept, null when no recorded concept has that name. */
    private static String firstChunkOf(List<Map<String, Object>> concepts, String normalizedName) {
        for (Map<String, Object> concept : concepts) {
            if (Concepts.normalize((String) concept.get("name")).equals(normalizedName)) {
                return (String) ((List<Map<String, Object>>) concept.get("mentions")).get(0).get("chunk");
            }
        }
        return null;
    }

    private static String label(String text) {
        return text.strip().toUpperCase(Locale.ROOT);
    }

    /**
     * Where {@code quote} lies in {@code text}: start and end (exclusive) in code points, 0-based in the text; found as
     * written, else with any run of white space matching any other. Null when it is not there.
     */
    static int[] find(String text, String quote) {
        int at = text.indexOf(quote);
        int length = quote.length();
        if (at < 0) {
            String[] words = quote.strip().split("\\s+");
            StringBuilder pattern = new StringBuilder();
            for (String word : words) {
                pattern.append(pattern.isEmpty() ? "" : "\\s+").append(Pattern.quote(word));
            }
            Matcher matcher = Pattern.compile(pattern.toString()).matcher(text);
            if (words.length == 0 || words[0].isEmpty() || !matcher.find()) {
                return null;
            }
            at = matcher.start();
            length = matcher.end() - matcher.start();
        }
        int start = text.codePointCount(0, at);
        return new int[] {start, start + text.codePointCount(at, at + length)};
    }

    private static String cut(String text, int max) {
        return SafeText.cutWithEllipsis(text, max);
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
}
