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
     * The summaries to read, at most {@link #MAX_SELECTED}.
     *
     * @param total how many were stored for the part before the cap (the book's own summary included)
     */
    public record Selection(List<SectionSummary> summaries, int total) {
        public Selection {
            summaries = List.copyOf(summaries);
        }

        /** The cap left some summaries out. */
        public boolean capped() {
            return summaries.size() < total;
        }

        /** Summaries of sections shown (the book's own summary is not one). */
        public int sectionsShown() {
            return (int) summaries.stream().filter(s -> s.level() != Level.BOOK).count();
        }

        /** Summaries of sections stored (the book's own summary is not one). */
        public int sectionsTotal() {
            return total - (summaries.size() - sectionsShown());
        }
    }

    /** {@link #selection} without the count. */
    public List<SectionSummary> select(BookId bookId, UUID sectionId, long charStart, long charEnd) {
        return selection(bookId, sectionId, charStart, charEnd).summaries();
    }

    /**
     * The summaries to read for a part of a book. {@code sectionId} null: the whole book, so the book's summary and the
     * summaries of its top units. A section: its own summary when it has one, otherwise the summaries of the units inside
     * it that no other selected summary contains. Empty when nothing is summarised there (yet). More than
     * {@link #MAX_SELECTED} are cut to an even spread over the part, never to its first ones.
     *
     * @param charStart the section's range in the book text; ignored for the whole book
     */
    public Selection selection(BookId bookId, UUID sectionId, long charStart, long charEnd) {
        long generation = index.chunkGeneration(bookId).orElse(-1L);
        if (sectionId == null) {
            List<SectionSummary> all = query(bookId, generation, "level = 'BOOK' OR top", null, 0, 0);
            return new Selection(capped(all), all.size());
        }
        List<SectionSummary> own = query(bookId, generation, "section_id = :section", sectionId, 0, 0);
        if (!own.isEmpty()) {
            return new Selection(own, own.size());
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
        return new Selection(spread(chosen, MAX_SELECTED), chosen.size());
    }

    /**
     * At most {@link #MAX_SELECTED} summaries: the book's own, then the chapters, then leaf sections, in reading order;
     * chapters and leaves that do not all fit are spread evenly over the book (a 60-chapter book shows every other
     * chapter or so, not the first forty). A flat outline with hundreds of leaves therefore gives a sample of them
     * instead of a list too long to show any of them.
     */
    static List<SectionSummary> capped(List<SectionSummary> all) {
        if (all.size() <= MAX_SELECTED) {
            return all;
        }
        List<SectionSummary> chosen = new ArrayList<>(all.stream().filter(s -> s.level() == Level.BOOK).toList());
        List<SectionSummary> chapters = all.stream().filter(s -> s.level() == Level.CHAPTER).toList();
        chosen.addAll(spread(chapters, MAX_SELECTED - chosen.size()));
        List<SectionSummary> leaves = all.stream().filter(s -> s.level() == Level.LEAF).toList();
        chosen.addAll(spread(leaves, MAX_SELECTED - chosen.size()));
        return all.stream().filter(chosen::contains).toList();
    }

    /** {@code count} of the items, evenly spaced (the first one included), in order; all of them when there are fewer. */
    static <T> List<T> spread(List<T> items, int count) {
        if (count <= 0) {
            return List.of();
        }
        if (items.size() <= count) {
            return items;
        }
        List<T> picked = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            picked.add(items.get((int) ((long) i * items.size() / count)));
        }
        return picked;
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

    /** A stored summary with what a reader of the summaries shows besides its text. */
    public record Stored(SectionSummary summary, String model, java.time.Instant createdAt) {
    }

    /**
     * Every summary of the book's current text (the book's own and all sections), in reading order. For the reading
     * view; a summary of a text that is no longer the book's is not in it.
     */
    public List<Stored> stored(BookId bookId) {
        long generation = index.chunkGeneration(bookId).orElse(-1L);
        return jdbc.sql("""
                SELECT level, top, section_id, title, heading_path, char_start, char_end, summary,
                       supporting_chunk_ids::text, chunks_given, chunks_total, model, created_at
                FROM section_summary WHERE book_id = :book AND text_generation = :generation
                ORDER BY (level = 'BOOK') DESC, char_start NULLS FIRST, id""")
                .param("book", bookId.value()).param("generation", generation)
                .query((rs, n) -> new Stored(new SectionSummary(Level.valueOf(rs.getString(1)), rs.getBoolean(2),
                        rs.getObject(3, UUID.class), rs.getString(4), rs.getString(5), (Long) rs.getObject(6),
                        (Long) rs.getObject(7), com.personallibrary.shared.SummaryPreamble.strip(rs.getString(8)),
                        uuids(rs.getString(9)), rs.getInt(10), rs.getInt(11)), rs.getString(12),
                        rs.getTimestamp(13).toInstant())).list();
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
                (Long) rs.getObject(7),
                // summaries stored before the check existed may open with a remark about the passages
                com.personallibrary.shared.SummaryPreamble.strip(rs.getString(8)), uuids(rs.getString(9)), rs.getInt(10), rs.getInt(11))).list();
    }

    private static List<UUID> uuids(String array) {
        String inner = array.substring(1, array.length() - 1);
        if (inner.isBlank()) {
            return List.of();
        }
        List<UUID> ids = new ArrayList<>();
        for (String id : inner.split(",")) {
            try {
                ids.add(UUID.fromString(id.strip()));
            } catch (IllegalArgumentException unreadable) {
                // an old or damaged entry is left out: the summary is still read, with the supports that can be read
            }
        }
        return ids;
    }
}
