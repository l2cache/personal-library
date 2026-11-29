package com.personallibrary.knowledge;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import com.personallibrary.processing.BookIndex;
import com.personallibrary.processing.StageKey;
import com.personallibrary.shared.BookId;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

/**
 * Read access to the summaries the {@code SUMMARIZE} stage made: leaf sections, chapters and the book. Only the rows of
 * the text generation the book's chunks have now are served, so a summary of text that was extracted again is never
 * shown as current.
 */
@Service
public class SectionSummaries {

    /** The pipeline stage that makes the summaries. */
    public static final StageKey STAGE = new StageKey("SUMMARIZE");

    /** The most summaries one selection returns. */
    public static final int MAX_SELECTED = 40;

    public enum Level { LEAF, CHAPTER, BOOK }

    /**
     * @param sectionId          null for the book
     * @param charStart          start of the section in the book text (code points), null for the book; {@code charEnd} exclusive
     * @param supportingChunkIds the chunks the summary rests on, most important first
     * @param chunksGiven        how many of the section's chunks the model was given; {@code chunksTotal} how many it has
     */
    public record SectionSummary(Level level, boolean top, UUID sectionId, String title, String headingPath,
            Long charStart, Long charEnd, String text, List<UUID> supportingChunkIds, int chunksGiven,
            int chunksTotal) {
        public SectionSummary {
            supportingChunkIds = List.copyOf(supportingChunkIds);
        }

        /** The model saw only some of the section's text. */
        public boolean sampled() {
            return chunksGiven < chunksTotal;
        }
    }

    private final JdbcClient jdbc;
    private final BookIndex index;

    SectionSummaries(JdbcClient jdbc, BookIndex index) {
        this.jdbc = jdbc;
        this.index = index;
    }

    /**
     * The summaries to read for a part of a book. {@code sectionId} null: the whole book, so the book's summary and the
     * summaries of its top units. A section: its own summary when it has one, otherwise the summaries of the units inside
     * it that no other selected summary contains. Empty when nothing is summarised there (yet).
     *
     * @param charStart the section's range in the book text; ignored for the whole book
     */
    public List<SectionSummary> select(BookId bookId, UUID sectionId, long charStart, long charEnd) {
        long generation = index.chunkGeneration(bookId).orElse(-1L);
        if (sectionId == null) {
            return capped(query(bookId, generation, "level = 'BOOK' OR top", null, 0, 0));
        }
        List<SectionSummary> own = query(bookId, generation, "section_id = :section", sectionId, 0, 0);
        if (!own.isEmpty()) {
            return own;
        }
        List<SectionSummary> inside = query(bookId, generation,
                "level <> 'BOOK' AND char_start >= :start AND char_end <= :end", null, charStart, charEnd);
        List<SectionSummary> chosen = new ArrayList<>();
        for (SectionSummary s : inside) {
            boolean contained = inside.stream().anyMatch(o -> o != s && o.charStart() <= s.charStart()
                    && o.charEnd() >= s.charEnd() && (o.charStart() < s.charStart() || o.charEnd() > s.charEnd()));
            if (!contained) {
                chosen.add(s);
            }
        }
        return chosen.size() > MAX_SELECTED ? chosen.subList(0, MAX_SELECTED) : chosen;
    }

    /**
     * At most {@link #MAX_SELECTED} summaries: the book's own, then the chapters, then leaf sections spread evenly over
     * the rest of the book, in reading order. A flat outline with hundreds of leaves therefore gives a sample of them
     * instead of a list too long to show any of them.
     */
    static List<SectionSummary> capped(List<SectionSummary> all) {
        if (all.size() <= MAX_SELECTED) {
            return all;
        }
        List<SectionSummary> chosen = new ArrayList<>(all.stream().filter(s -> s.level() == Level.BOOK).toList());
        for (SectionSummary s : all) {
            if (s.level() == Level.CHAPTER && chosen.size() < MAX_SELECTED) {
                chosen.add(s);
            }
        }
        List<SectionSummary> leaves = all.stream().filter(s -> s.level() == Level.LEAF).toList();
        int room = MAX_SELECTED - chosen.size();
        for (int i = 0; i < room && !leaves.isEmpty(); i++) {
            chosen.add(leaves.get((int) ((long) i * leaves.size() / room)));
        }
        return all.stream().filter(chosen::contains).toList();
    }

    /** A part of a book the stage could not summarise (and tried again for in each run); {@code charEnd} exclusive. */
    public record Gap(Level level, UUID sectionId, String title, String headingPath, long charStart, long charEnd,
            String reason) {
    }

    /**
     * The sections of the book's current text that have no summary because the model gave none, in reading order; with
     * {@code start}/{@code end} only those inside that range of the book text (characters, 0-based, end exclusive).
     */
    public List<Gap> gaps(BookId bookId, long start, long end) {
        long generation = index.chunkGeneration(bookId).orElse(-1L);
        return jdbc.sql("""
                SELECT level, section_id, title, heading_path, char_start, char_end, reason FROM summary_gap
                WHERE book_id = :book AND text_generation = :generation AND char_start >= :start AND char_end <= :end
                ORDER BY char_start, section_id""").param("book", bookId.value()).param("generation", generation)
                .param("start", start).param("end", end)
                .query((rs, n) -> new Gap(Level.valueOf(rs.getString(1)), rs.getObject(2, UUID.class), rs.getString(3),
                        rs.getString(4), rs.getLong(5), rs.getLong(6), rs.getString(7))).list();
    }

    /** All gaps of the book's current text. */
    public List<Gap> gaps(BookId bookId) {
        return gaps(bookId, 0, Long.MAX_VALUE);
    }

    /** Whether the book has a summary of its own now. */
    public boolean hasBookSummary(BookId bookId) {
        long generation = index.chunkGeneration(bookId).orElse(-1L);
        return !query(bookId, generation, "level = 'BOOK'", null, 0, 0).isEmpty();
    }

    private List<SectionSummary> query(BookId bookId, long generation, String where, UUID section, long start,
            long end) {
        var statement = jdbc.sql("""
                SELECT level, top, section_id, title, heading_path, char_start, char_end, summary,
                       supporting_chunk_ids::text, chunks_given, chunks_total
                FROM section_summary WHERE book_id = :book AND text_generation = :generation AND (""" + where
                + ") ORDER BY (level = 'BOOK') DESC, char_start NULLS FIRST, id")
                .param("book", bookId.value()).param("generation", generation);
        if (where.contains(":section")) {
            statement = statement.param("section", section);
        }
        if (where.contains(":start")) {
            statement = statement.param("start", start).param("end", end);
        }
        return statement.query((rs, n) -> new SectionSummary(Level.valueOf(rs.getString(1)), rs.getBoolean(2),
                rs.getObject(3, UUID.class), rs.getString(4), rs.getString(5), (Long) rs.getObject(6),
                (Long) rs.getObject(7), rs.getString(8), uuids(rs.getString(9)), rs.getInt(10), rs.getInt(11))).list();
    }

    private static List<UUID> uuids(String array) {
        String inner = array.substring(1, array.length() - 1);
        if (inner.isBlank()) {
            return List.of();
        }
        List<UUID> ids = new ArrayList<>();
        for (String id : inner.split(",")) {
            ids.add(UUID.fromString(id.strip()));
        }
        return ids;
    }
}
