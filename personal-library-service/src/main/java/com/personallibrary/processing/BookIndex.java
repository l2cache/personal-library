package com.personallibrary.processing;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import com.personallibrary.catalog.BookService;
import com.personallibrary.shared.BookId;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import com.personallibrary.shared.SafeText;

/**
 * What is indexed of a book: its chunks and, per embedding space, how many of them are embedded. A book is
 * <em>ready for questions in a space</em> when every chunk of it is embedded there (and it has chunks); a book that
 * is re-chunked is not ready again until the new chunks are embedded, so a reader of this port never sees a book
 * that is half indexed as ready.
 */
@Service
public class BookIndex {

    /** @param readyAt null while chunks of the book lack their vector in the space */
    public record SpaceState(EmbeddingSpace space, int embeddedChunks, int totalChunks, Instant readyAt) {

        public boolean ready() {
            return readyAt != null;
        }
    }

    /** The chunks of a book and where they are embedded; the active space comes first. */
    public record Summary(int chunks, long tokens, Instant builtAt, List<SpaceState> spaces) {
    }

    private final JdbcClient jdbc;
    private final BookService books;

    BookIndex(JdbcClient jdbc, BookService books) {
        this.jdbc = jdbc;
        this.books = books;
    }

    /**
     * @return empty until the chunks of the book exist
     * @throws com.personallibrary.shared.ApiException {@code BOOK_NOT_FOUND} (404)
     */
    public Optional<Summary> summary(BookId bookId) {
        books.get(bookId);
        return jdbc.sql("SELECT chunk_count, token_count, built_at FROM chunk_set WHERE book_id = :id")
                .param("id", bookId.value())
                .query((rs, n) -> new Object[] {rs.getInt(1), rs.getLong(2), rs.getTimestamp(3).toInstant()})
                .optional().map(head -> new Summary((Integer) head[0], (Long) head[1], (Instant) head[2],
                        spaces(bookId)));
    }

    /** A passage of the opening of a book, with the section it belongs to. */
    public record OpeningPassage(String sectionTitle, String sectionKind, int pageStart, String text) {
    }

    /**
     * The first passages of the book's own text (front matter, parts, chapters, sections, appendices; never the contents,
     * index, bibliography, glossary or back matter), in reading order, cut to about {@code maxChars} characters in
     * total. Empty while the book has no chunks. The evidence of tagging and categorisation: what the book is about.
     */
    public List<OpeningPassage> openingPassages(BookId bookId, int maxChars) {
        List<OpeningPassage> all = jdbc.sql("""
                SELECT section_title, section_kind, page_start, text FROM chunk
                WHERE book_id = :id AND section_kind IN ('FRONT_MATTER', 'PART', 'CHAPTER', 'SECTION', 'APPENDIX')
                ORDER BY ordinal LIMIT 60""").param("id", bookId.value())
                .query((rs, n) -> new OpeningPassage(rs.getString(1), rs.getString(2), rs.getInt(3), rs.getString(4)))
                .list();
        List<OpeningPassage> taken = new java.util.ArrayList<>();
        int used = 0;
        for (OpeningPassage passage : all) {
            if (used >= maxChars) {
                break;
            }
            String text = SafeText.cut(passage.text(), maxChars - used);
            taken.add(new OpeningPassage(passage.sectionTitle(), passage.sectionKind(), passage.pageStart(), text));
            used += text.length();
        }
        return taken;
    }

    /**
     * A chunk's own text for a reader that works on the book text (a summary): {@code text} starts at the chunk's core,
     * the overlap that repeats the end of the previous chunk is not in it.
     */
    public record ChunkText(UUID id, UUID sectionId, int ordinal, int pageStart, int pageEnd, String text,
            String textHash) {
    }

    /** The generation of the text the book's chunks were cut from; empty while the book has no chunks. */
    public Optional<Long> chunkGeneration(BookId bookId) {
        return jdbc.sql("SELECT text_generation FROM chunk_set WHERE book_id = :id").param("id", bookId.value())
                .query(Long.class).optional();
    }

    /**
     * The chunks that belong to the given sections, in reading order, with their own text (no overlap). A chunk belongs
     * to the section whose own text it was cut from.
     */
    public List<ChunkText> chunksOfSections(BookId bookId, java.util.Collection<UUID> sectionIds) {
        if (sectionIds.isEmpty()) {
            return List.of();
        }
        String ids = "{" + sectionIds.stream().map(UUID::toString).collect(java.util.stream.Collectors.joining(",")) + "}";
        return jdbc.sql("""
                SELECT id, section_id, ordinal, page_start, page_end, text, text_hash, core_start - char_start
                FROM chunk WHERE book_id = :id AND section_id = ANY (CAST(:sections AS uuid[])) ORDER BY ordinal""")
                .param("id", bookId.value()).param("sections", ids)
                .query((rs, n) -> {
                    String text = rs.getString(6);
                    int overlap = (int) Math.min(rs.getLong(8), text.codePointCount(0, text.length()));
                    return new ChunkText(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getInt(3),
                            rs.getInt(4), rs.getInt(5), text.substring(text.offsetByCodePoints(0, overlap)),
                            rs.getString(7));
                }).list();
    }

    /**
     * A chunk with its own text placed in the book: {@code coreStart} is the offset of the first character of
     * {@code text} in the book text of the chunk set's generation (Unicode code points, 0-based) and {@code charEnd} the
     * end, exclusive. {@code text} is the chunk's own text without the overlap that repeats the previous chunk.
     * {@code sectionKind} is the kind name of the section it was cut from.
     */
    public record PlacedChunk(UUID id, UUID sectionId, String sectionKind, String sectionTitle, String headingPath,
            int ordinal, long coreStart, long charEnd, int pageStart, int pageEnd, String text, String textHash) {
    }

    private static PlacedChunk placed(java.sql.ResultSet rs) throws java.sql.SQLException {
        String text = rs.getString("text");
        int overlap = (int) Math.min(rs.getLong("core_start") - rs.getLong("char_start"),
                text.codePointCount(0, text.length()));
        return new PlacedChunk(rs.getObject("id", UUID.class), rs.getObject("section_id", UUID.class),
                rs.getString("section_kind"), rs.getString("section_title"), rs.getString("heading_path"),
                rs.getInt("ordinal"), rs.getLong("core_start"), rs.getLong("char_end"), rs.getInt("page_start"),
                rs.getInt("page_end"), text.substring(text.offsetByCodePoints(0, overlap)), rs.getString("text_hash"));
    }

    private static final String PLACED_COLUMNS = "id, section_id, section_kind, section_title, heading_path, ordinal,"
            + " char_start, core_start, char_end, page_start, page_end, text, text_hash";

    /**
     * The chunks of the book's own text (parts, chapters, sections and appendices; not the front matter, contents,
     * index, bibliography, glossary or back matter), in reading order. Empty while the book has no chunks.
     */
    public List<PlacedChunk> contentChunks(BookId bookId) {
        return jdbc.sql("SELECT " + PLACED_COLUMNS + " FROM chunk WHERE book_id = :id AND section_kind IN ('PART',"
                + " 'CHAPTER', 'SECTION', 'APPENDIX') ORDER BY ordinal").param("id", bookId.value())
                .query((rs, n) -> placed(rs)).list();
    }

    /**
     * Like {@link #contentChunks} without the text: {@code text} is empty, every other field is as there. For work that
     * only needs where the chunks lie (their sections, pages, hashes and extent) and reads the text of a few of them
     * with {@link #chunksByIds}.
     */
    public List<PlacedChunk> contentOutline(BookId bookId) {
        return jdbc.sql("SELECT id, section_id, section_kind, section_title, heading_path, ordinal, core_start, char_end,"
                + " page_start, page_end, text_hash FROM chunk WHERE book_id = :id AND section_kind IN ('PART',"
                + " 'CHAPTER', 'SECTION', 'APPENDIX') ORDER BY ordinal").param("id", bookId.value())
                .query((rs, n) -> new PlacedChunk(rs.getObject("id", UUID.class), rs.getObject("section_id", UUID.class),
                        rs.getString("section_kind"), rs.getString("section_title"), rs.getString("heading_path"),
                        rs.getInt("ordinal"), rs.getLong("core_start"), rs.getLong("char_end"), rs.getInt("page_start"),
                        rs.getInt("page_end"), "", rs.getString("text_hash"))).list();
    }

    /**
     * A chunk of {@link #contentOutlineSized} and the length of its own text.
     *
     * @param textLength length of the chunk's text without the overlap in UTF-16 units, exactly the
     *                   {@code String.length()} of {@link PlacedChunk#text} as {@link #chunksByIds} gives it
     */
    public record SizedChunk(PlacedChunk chunk, int textLength) {
    }

    /**
     * {@link #contentOutline} with the length of each chunk's own text, worked out in the database (no text is read):
     * the code points of the text after the overlap, plus one for each code point outside the Basic Multilingual Plane
     * (a surrogate pair in Java).
     */
    public List<SizedChunk> contentOutlineSized(BookId bookId) {
        return jdbc.sql("""
                SELECT id, section_id, section_kind, section_title, heading_path, ordinal, core_start, char_end,
                       page_start, page_end, text_hash,
                       2 * char_length(own) - char_length(regexp_replace(own, '[\\U00010000-\\U0010FFFF]', '', 'g'))
                FROM (SELECT id, section_id, section_kind, section_title, heading_path, ordinal, core_start, char_end,
                             page_start, page_end, text_hash,
                             substr(text, greatest(0, least(core_start - char_start, char_length(text)))::int + 1) AS own
                      FROM chunk WHERE book_id = :id AND section_kind IN ('PART', 'CHAPTER', 'SECTION', 'APPENDIX')) c
                ORDER BY ordinal""").param("id", bookId.value())
                .query((rs, n) -> new SizedChunk(new PlacedChunk(rs.getObject("id", UUID.class),
                        rs.getObject("section_id", UUID.class), rs.getString("section_kind"),
                        rs.getString("section_title"), rs.getString("heading_path"), rs.getInt("ordinal"),
                        rs.getLong("core_start"), rs.getLong("char_end"), rs.getInt("page_start"),
                        rs.getInt("page_end"), "", rs.getString("text_hash")), rs.getInt(12))).list();
    }

    /** The chunks with these ids (those the book still has), in reading order. */
    public List<PlacedChunk> chunksByIds(BookId bookId, java.util.Collection<UUID> chunkIds) {
        if (chunkIds.isEmpty()) {
            return List.of();
        }
        return jdbc.sql("SELECT " + PLACED_COLUMNS + " FROM chunk WHERE book_id = :id AND id = ANY (CAST(:ids AS uuid[]))"
                + " ORDER BY ordinal").param("id", bookId.value())
                .param("ids", "{" + chunkIds.stream().map(UUID::toString).collect(java.util.stream.Collectors.joining(","))
                        + "}").query((rs, n) -> placed(rs)).list();
    }

    /** Where a chunk lies, without its text: the PDF page it starts on and the span of its own text in the book text. */
    public record ChunkPlace(UUID id, int pageStart, long coreStart, long charEnd) {
    }

    /** {@link ChunkPlace} of the chunks with these ids that the book still has; no text is read. */
    public List<ChunkPlace> chunkPlaces(BookId bookId, java.util.Collection<UUID> chunkIds) {
        if (chunkIds.isEmpty()) {
            return List.of();
        }
        return jdbc.sql("SELECT id, page_start, core_start, char_end FROM chunk WHERE book_id = :id AND id = ANY ("
                + "CAST(:ids AS uuid[]))").param("id", bookId.value())
                .param("ids", "{" + chunkIds.stream().map(UUID::toString).collect(java.util.stream.Collectors.joining(","))
                        + "}")
                .query((rs, n) -> new ChunkPlace(rs.getObject(1, UUID.class), rs.getInt(2), rs.getLong(3), rs.getLong(4)))
                .list();
    }

    private List<SpaceState> spaces(BookId bookId) {
        return jdbc.sql("""
                SELECT s.id, s.key, s.vendor, s.model, s.dimensions, s.status, coalesce(b.embedded_chunks, 0),
                       coalesce(b.total_chunks, 0), b.ready_at
                FROM embedding_space s LEFT JOIN book_embedding_state b ON b.space_id = s.id AND b.book_id = :id
                ORDER BY (s.status = 'ACTIVE') DESC, s.id""").param("id", bookId.value())
                .query((rs, n) -> {
                    Timestamp at = rs.getTimestamp(9);
                    return new SpaceState(new EmbeddingSpace(rs.getInt(1), rs.getString(2), rs.getString(3),
                            rs.getString(4), rs.getInt(5), "ACTIVE".equals(rs.getString(6))), rs.getInt(7),
                            rs.getInt(8), at == null ? null : at.toInstant());
                }).list();
    }

    /** Whether every chunk of the book is embedded in the space. */
    public boolean readyForQuestions(BookId bookId, String spaceKey) {
        return jdbc.sql("""
                SELECT EXISTS (SELECT 1 FROM book_embedding_state b JOIN embedding_space s ON s.id = b.space_id
                               WHERE b.book_id = :id AND s.key = :key AND b.ready_at IS NOT NULL)""")
                .param("id", bookId.value()).param("key", spaceKey).query(Boolean.class).single();
    }

    /**
     * The mean of the chunk vectors of the book in the space: one vector that says what the book is about, to compare
     * with the vector of a tag. Empty unless the book is ready for questions in the space (a mean over some of the
     * chunks would describe part of the book).
     */
    public Optional<float[]> meanVector(BookId bookId, EmbeddingSpace space) {
        if (!readyForQuestions(bookId, space.key())) {
            return Optional.empty();
        }
        String text = jdbc.sql("SELECT avg(embedding::vector(" + space.dimensions() + "))::text FROM chunk_embedding"
                + " WHERE book_id = :id AND space_id = :space").param("id", bookId.value())
                .param("space", space.id()).query(String.class).optional().orElse(null);
        if (text == null) {
            return Optional.empty();
        }
        String[] parts = text.substring(1, text.length() - 1).split(",");
        float[] vector = new float[parts.length];
        for (int i = 0; i < parts.length; i++) {
            vector[i] = Float.parseFloat(parts[i]);
        }
        return Optional.of(vector);
    }

    /**
     * How far a book is for questions in a space.
     *
     * @param chunkGeneration the text generation the book's chunks were cut from; null when it has no chunks
     * @param ready           every chunk is embedded in the space (and there is at least one)
     */
    public record Readiness(UUID bookId, Long chunkGeneration, int embeddedChunks, int totalChunks, boolean ready) {
    }

    /** {@link Readiness} of the books that have chunks (a book without chunks has no entry), for one space. */
    public java.util.Map<UUID, Readiness> readiness(java.util.Collection<UUID> bookIds, String spaceKey) {
        java.util.Map<UUID, Readiness> result = new java.util.HashMap<>();
        if (bookIds.isEmpty()) {
            return result;
        }
        jdbc.sql("""
                SELECT cs.book_id, cs.text_generation, cs.chunk_count, coalesce(b.embedded_chunks, 0),
                       b.ready_at IS NOT NULL
                FROM chunk_set cs
                LEFT JOIN embedding_space s ON s.key = :key
                LEFT JOIN book_embedding_state b ON b.book_id = cs.book_id AND b.space_id = s.id
                WHERE cs.book_id = ANY (SELECT unnest(CAST(:ids AS uuid[])))""")
                .param("key", spaceKey).param("ids", "{" + bookIds.stream().map(UUID::toString)
                        .collect(java.util.stream.Collectors.joining(",")) + "}")
                .query((rs, n) -> {
                    UUID id = rs.getObject(1, UUID.class);
                    result.put(id, new Readiness(id, rs.getLong(2), rs.getInt(4), rs.getInt(3), rs.getBoolean(5)));
                    return 0;
                }).list();
        return result;
    }

    /**
     * The pages a stretch of the book's text lies on.
     *
     * @param startPage   PDF page of the first character; {@code endPage} of the last
     * @param startLabel  printed label of the first page, null when it has none; {@code endLabel} likewise
     */
    public record PageSpan(int startPage, int endPage, String startLabel, String endLabel) {
    }

    /**
     * The pages the characters {@code [charStart, charEnd)} of the text of {@code generation} lie on, or empty when the
     * book has no text of that generation now (it was extracted again) or no page holds the range. Used to place a
     * part of a passage, which a passage knows only as a whole.
     */
    public Optional<PageSpan> pageSpan(UUID bookId, long generation, long charStart, long charEnd) {
        long last = Math.max(charStart, charEnd - 1);
        return jdbc.sql("""
                SELECT p.page_no, p.printed_label, p.char_start, p.char_end
                FROM book_page p JOIN book_text t ON t.book_id = p.book_id AND t.generation = p.generation
                WHERE p.book_id = :id AND p.generation = :generation
                  AND p.char_end >= :start AND p.char_start <= :last
                ORDER BY p.page_no""")
                .param("id", bookId).param("generation", generation).param("start", charStart).param("last", last)
                .query((rs, n) -> new Object[] {rs.getInt(1), rs.getString(2), rs.getLong(3), rs.getLong(4)}).list()
                .stream().collect(java.util.stream.Collectors.collectingAndThen(java.util.stream.Collectors.toList(),
                        rows -> {
                            if (rows.isEmpty()) {
                                return Optional.<PageSpan>empty();
                            }
                            Object[] first = rows.stream().filter(r -> (Long) r[2] <= charStart).reduce((a, b) -> b)
                                    .orElse(rows.get(0));
                            Object[] end = rows.stream().filter(r -> (Long) r[2] <= last).reduce((a, b) -> b)
                                    .orElse(rows.get(rows.size() - 1));
                            return Optional.of(new PageSpan((Integer) first[0], (Integer) end[0],
                                    (String) first[1], (String) end[1]));
                        }));
    }

    /** The books that are ready for questions in the space. */
    public List<UUID> readyBooks(String spaceKey) {
        return jdbc.sql("""
                SELECT b.book_id FROM book_embedding_state b JOIN embedding_space s ON s.id = b.space_id
                WHERE s.key = :key AND b.ready_at IS NOT NULL ORDER BY b.ready_at""")
                .param("key", spaceKey).query(UUID.class).list();
    }
}
