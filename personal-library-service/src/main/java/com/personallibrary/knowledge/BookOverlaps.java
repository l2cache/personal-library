package com.personallibrary.knowledge;

import java.util.ArrayList;
import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;
import java.util.UUID;

import com.personallibrary.knowledge.KnowledgeGraph.KnowledgeBook;
import com.personallibrary.processing.BookIndex;
import com.personallibrary.shared.BookId;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

/**
 * What a book shares with the other books of the library: for each book with overlapping sections, the share of this
 * book's text and of the other's that lies in them and the pairs of sections with the shared topic. Seen from the book
 * asked about, whatever the order the pair is stored in: {@code mine} is that book's side.
 */
@Service
public class BookOverlaps {

    public static final int MAX_BOOKS = 100;
    public static final int MAX_SECTIONS = 50;

    /** One side of a section pair; {@code readerPath} opens the reader at the section. */
    public record OverlapSide(UUID sectionId, String title, String headingPath, int pdfPage, String readerPath) {
    }

    /** @param level {@code overlapping} or {@code near-duplicate}; {@code similarity} mean cosine of the matching chunks */
    public record SectionOverlapPair(OverlapSide mine, OverlapSide theirs, String level, double score, double similarity, String topic,
            @Schema(nullable = true) UUID topicConceptId) {
    }

    /**
     * @param score        the larger of the two shares
     * @param sharedMine   the share of this book's text in the overlapping sections (0..1); {@code sharedTheirs} the other's
     */
    public record BookOverlap(KnowledgeBook other, double score, double sharedMine, double sharedTheirs,
            List<SectionOverlapPair> sections) {
    }

    private final JdbcClient jdbc;
    private final BookIndex index;

    BookOverlaps(JdbcClient jdbc, BookIndex index) {
        this.jdbc = jdbc;
        this.index = index;
    }

    /** The books that overlap with the book, the largest overlap first. */
    public List<BookOverlap> of(BookId bookId) {
        UUID self = bookId.value();
        List<Object[]> books = jdbc.sql("""
                SELECT CASE WHEN book_a = :id THEN book_b ELSE book_a END, score,
                       CASE WHEN book_a = :id THEN shared_ratio_a ELSE shared_ratio_b END,
                       CASE WHEN book_a = :id THEN shared_ratio_b ELSE shared_ratio_a END,
                       generation_a, generation_b
                FROM book_overlap WHERE book_a = :id OR book_b = :id ORDER BY score DESC, 1 LIMIT :limit""")
                .param("id", self).param("limit", MAX_BOOKS).query((rs, n) -> new Object[] {
                        rs.getObject(1, UUID.class), rs.getDouble(2), rs.getDouble(3), rs.getDouble(4), rs.getLong(5),
                        rs.getLong(6)}).list();
        List<BookOverlap> result = new ArrayList<>();
        for (Object[] row : books) {
            UUID other = (UUID) row[0];
            result.add(new BookOverlap(bookRef(other), (Double) row[1], (Double) row[2], (Double) row[3],
                    sections(self, other, (Long) row[4], (Long) row[5])));
        }
        return result;
    }

    /**
     * What the two books share, seen from {@code self}; empty when no pair of sections of the two overlaps (or the pair was
     * never compared).
     */
    public java.util.Optional<BookOverlap> pair(BookId selfId, BookId otherId) {
        UUID self = selfId.value();
        UUID other = otherId.value();
        UUID a = self.compareTo(other) < 0 ? self : other;
        UUID b = a.equals(self) ? other : self;
        return jdbc.sql("""
                SELECT score, shared_ratio_a, shared_ratio_b, generation_a, generation_b FROM book_overlap
                WHERE book_a = :a AND book_b = :b""").param("a", a).param("b", b).query((rs, n) -> {
                    boolean selfFirst = a.equals(self);
                    return new BookOverlap(bookRef(other), rs.getDouble(1), rs.getDouble(selfFirst ? 2 : 3),
                            rs.getDouble(selfFirst ? 3 : 2), sections(self, other, rs.getLong(4), rs.getLong(5)));
                }).optional();
    }

    /** @param storedA the text generation of book a the overlap was computed on; the same for b */
    private List<SectionOverlapPair> sections(UUID self, UUID other, long storedA, long storedB) {
        boolean selfFirst = self.compareTo(other) < 0;
        UUID a = selfFirst ? self : other;
        UUID b = selfFirst ? other : self;
        // a span is highlighted only on the text it was computed on
        boolean currentA = index.chunkGeneration(new BookId(a)).orElse(-1L) == storedA;
        boolean currentB = index.chunkGeneration(new BookId(b)).orElse(-1L) == storedB;
        return jdbc.sql("""
                SELECT section_a, section_b, title_a, title_b, heading_path_a, heading_path_b, char_start_a, char_end_a,
                       char_start_b, char_end_b, pdf_page_a, pdf_page_b, level, score, similarity, topic_label,
                       topic_concept_id
                FROM section_overlap WHERE book_a = :a AND book_b = :b ORDER BY score DESC, similarity DESC, id
                LIMIT :limit""").param("a", a).param("b", b).param("limit", MAX_SECTIONS).query((rs, n) -> {
                    OverlapSide left = new OverlapSide(rs.getObject(1, UUID.class), rs.getString(3), rs.getString(5), rs.getInt(11),
                            KnowledgeGraph.readerPath(a, rs.getInt(11), currentA ? rs.getLong(7) : null,
                                    currentA ? rs.getLong(8) : null, storedA));
                    OverlapSide right = new OverlapSide(rs.getObject(2, UUID.class), rs.getString(4), rs.getString(6), rs.getInt(12),
                            KnowledgeGraph.readerPath(b, rs.getInt(12), currentB ? rs.getLong(9) : null,
                                    currentB ? rs.getLong(10) : null, storedB));
                    return new SectionOverlapPair(selfFirst ? left : right, selfFirst ? right : left, rs.getString(13),
                            rs.getDouble(14), rs.getDouble(15), rs.getString(16), rs.getObject(17, UUID.class));
                }).list();
    }

    private KnowledgeBook bookRef(UUID id) {
        return jdbc.sql("SELECT title, authors FROM book_card WHERE book_id = :id").param("id", id)
                .query((rs, n) -> new KnowledgeBook(id, rs.getString(1), List.of((String[]) rs.getArray(2).getArray())))
                .optional().orElse(new KnowledgeBook(id, "", List.of()));
    }
}
