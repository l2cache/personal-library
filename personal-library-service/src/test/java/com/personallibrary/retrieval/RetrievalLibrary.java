package com.personallibrary.retrieval;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import com.personallibrary.catalog.IndexingProgress;
import com.personallibrary.catalog.IndexingStatus;
import com.personallibrary.model.CallContext;
import com.personallibrary.model.EmbeddingGateway;
import com.personallibrary.processing.EmbeddingSpace;
import com.personallibrary.processing.EmbeddingSpaces;
import com.personallibrary.processing.SectionTree.Kind;
import com.personallibrary.shared.BookId;

import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Seeds the text, the section tree, the chunks and their (stub) embeddings of a book that was uploaded through the
 * API, in the active embedding space, and marks the book ready: what the pipeline stages would have written, without
 * running them. Sections are given in document order; a section's own chunks come before its children.
 */
public final class RetrievalLibrary {

    public static final String SEPARATOR = " › ";

    /** @param parent index of the parent section in the list, -1 for a top-level section */
    public record Sec(String title, Kind kind, int parent, List<String> chunks) {
    }

    public static Sec sec(String title, Kind kind, int parent, String... chunks) {
        return new Sec(title, kind, parent, List.of(chunks));
    }

    /** What was written. {@code chunkIds} are in ordinal order; {@code chunkSections} gives the section of each. */
    public record Seeded(UUID bookId, long generation, List<UUID> sectionIds, List<UUID> chunkIds,
            List<Integer> chunkSections, List<long[]> sectionRanges) {
    }

    private final JdbcTemplate jdbc;
    private final EmbeddingGateway embeddings;
    private final EmbeddingSpaces spaces;
    private final IndexingProgress progress;

    public RetrievalLibrary(JdbcTemplate jdbc, EmbeddingGateway embeddings, EmbeddingSpaces spaces,
            IndexingProgress progress) {
        this.jdbc = jdbc;
        this.embeddings = embeddings;
        this.spaces = spaces;
        this.progress = progress;
    }

    /** Replaces everything the book has of text, tree and chunks; a section's id is new every time. */
    public Seeded seed(UUID book, long generation, boolean overlap, boolean printedLabels, List<Sec> sections) {
        clear(book);
        EmbeddingSpace space = spaces.active();
        int n = sections.size();
        long[] start = new long[n];
        long[] end = new long[n];
        List<long[]> chunkOffsets = new ArrayList<>(); // charStart, coreStart, charEnd
        List<String> chunkTexts = new ArrayList<>();
        List<Integer> chunkSection = new ArrayList<>();
        long position = 0;
        for (int i = 0; i < n; i++) {
            start[i] = position;
            String previous = null;
            for (String text : sections.get(i).chunks()) {
                String prefix = overlap && previous != null ? previous.substring(Math.max(0, previous.length() - 15))
                        : "";
                chunkOffsets.add(new long[] {position - prefix.length(), position, position + text.length()});
                chunkTexts.add(prefix + text);
                chunkSection.add(i);
                position += text.length();
                previous = text;
            }
            end[i] = position;
        }
        for (int i = n - 1; i >= 0; i--) {
            int parent = sections.get(i).parent();
            if (parent >= 0) {
                end[parent] = Math.max(end[parent], end[i]);
            }
        }
        List<UUID> sectionIds = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            sectionIds.add(UUID.randomUUID());
        }
        jdbc.update("""
                INSERT INTO book_text (book_id, generation, extractor_version, page_count, char_count, text_pages,
                                       failed_pages, has_text_layer)
                VALUES (?, ?, 'test', 10, ?, 10, 0, true)
                ON CONFLICT (book_id) DO UPDATE SET generation = EXCLUDED.generation""", book, generation, position);
        jdbc.update("""
                INSERT INTO section_tree (book_id, text_generation, extractor_version, source)
                VALUES (?, ?, 'test', 'TOC')""", book, generation);
        List<long[]> ranges = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            Sec s = sections.get(i);
            int firstChunk = chunkSection.indexOf(i);
            int page = 1 + Math.max(firstChunk, 0) / 3;
            int lastChunk = lastChunkOfSubtree(sections, chunkSection, i);
            int endPage = Math.max(page, 1 + Math.max(lastChunk, 0) / 3);
            jdbc.update("""
                    INSERT INTO section (id, book_id, parent_id, ordinal, level, kind, kind_basis, title,
                        printed_page_label, pdf_page_start, pdf_page_end, char_start, char_end, source, page_basis,
                        start_basis)
                    VALUES (?, ?, ?, ?, ?, ?, 'HEURISTIC', ?, ?, ?, ?, ?, ?, 'TOC', 'LABEL', 'HEADING')""",
                    sectionIds.get(i), book, s.parent() < 0 ? null : sectionIds.get(s.parent()), i,
                    depth(sections, i), s.kind().name(), s.title(), printedLabels ? String.valueOf(page + 10) : null,
                    page, endPage, start[i], end[i]);
            ranges.add(new long[] {start[i], end[i]});
        }
        jdbc.update("""
                INSERT INTO chunk_set (book_id, text_generation, tree_built_at, fingerprint, chunk_count, token_count)
                VALUES (?, ?, now(), 'seed', ?, 0)""", book, generation, chunkTexts.size());
        List<float[]> vectors = chunkTexts.isEmpty() ? List.of()
                : embeddings.embed(EmbeddingGateway.Call.of(chunkTexts, EmbeddingGateway.Purpose.DOCUMENT,
                        CallContext.of("test.seed"))).vectors();
        List<UUID> chunkIds = new ArrayList<>();
        for (int o = 0; o < chunkTexts.size(); o++) {
            int s = chunkSection.get(o);
            UUID id = UUID.randomUUID();
            chunkIds.add(id);
            int page = 1 + o / 3;
            long[] off = chunkOffsets.get(o);
            jdbc.update("""
                    INSERT INTO chunk (id, book_id, ordinal, section_id, section_kind, section_title, heading_path,
                        char_start, core_start, char_end, page_start, page_end, label_start, label_end, token_count,
                        text, text_hash)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 10, ?, ?)""", id, book, o, sectionIds.get(s),
                    sections.get(s).kind().name(), sections.get(s).title(), headingPath(sections, s), off[0], off[1],
                    off[2], page, page, printedLabels ? String.valueOf(page + 10) : null,
                    printedLabels ? String.valueOf(page + 10) : null, chunkTexts.get(o), id.toString());
            jdbc.update("""
                    INSERT INTO chunk_embedding (chunk_id, space_id, book_id, embedding)
                    VALUES (?, ?, ?, CAST(? AS vector))""", id, space.id(), book, literal(vectors.get(o)));
        }
        if (!chunkIds.isEmpty()) {
            jdbc.update("""
                    INSERT INTO book_embedding_state (book_id, space_id, embedded_chunks, total_chunks, ready_at)
                    VALUES (?, ?, ?, ?, now())""", book, space.id(), chunkIds.size(), chunkIds.size());
            progress.setStatus(new BookId(book), IndexingStatus.READY);
            progress.setQuestionReadiness(new BookId(book), space.key(), Instant.now());
        }
        return new Seeded(book, generation, sectionIds, chunkIds, chunkSection, ranges);
    }

    /** A book of one chapter with the given chunks. */
    public Seeded seedChapters(UUID book, String... chunks) {
        return seed(book, 1, false, true, List.of(sec("Chapter One", Kind.CHAPTER, -1, chunks)));
    }

    public void clear(UUID book) {
        EmbeddingSpace space = spaces.active();
        // the uploaded file's own jobs would index the book again, and a job engine that runs later in the same JVM
        // would run them (and use up what other tests arm at the stub vendor): the seeded data is the book's index
        jdbc.update("UPDATE processing_job SET status = 'SKIPPED' WHERE book_id = ? AND status IN ('PENDING', "
                + "'AWAITING_BATCH')", book);
        jdbc.update("DELETE FROM chunk WHERE book_id = ?", book);
        jdbc.update("DELETE FROM chunk_set WHERE book_id = ?", book);
        jdbc.update("DELETE FROM book_embedding_state WHERE book_id = ? AND space_id = ?", book, space.id());
        jdbc.update("DELETE FROM section WHERE book_id = ?", book);
        jdbc.update("DELETE FROM section_tree WHERE book_id = ?", book);
        progress.setQuestionReadiness(new BookId(book), null, null);
    }

    private static int depth(List<Sec> sections, int i) {
        int depth = 1;
        for (int p = sections.get(i).parent(); p >= 0; p = sections.get(p).parent()) {
            depth++;
        }
        return depth;
    }

    private static String headingPath(List<Sec> sections, int i) {
        List<String> titles = new ArrayList<>();
        for (int s = i; s >= 0; s = sections.get(s).parent()) {
            titles.add(0, sections.get(s).title());
        }
        return String.join(SEPARATOR, titles);
    }

    private static int lastChunkOfSubtree(List<Sec> sections, List<Integer> chunkSection, int i) {
        int last = -1;
        for (int o = 0; o < chunkSection.size(); o++) {
            for (int s = chunkSection.get(o); s >= 0; s = sections.get(s).parent()) {
                if (s == i) {
                    last = o;
                    break;
                }
            }
        }
        return last;
    }

    private static String literal(float[] vector) {
        StringBuilder text = new StringBuilder("[");
        for (int i = 0; i < vector.length; i++) {
            if (i > 0) {
                text.append(',');
            }
            text.append(vector[i]);
        }
        return text.append(']').toString();
    }
}
