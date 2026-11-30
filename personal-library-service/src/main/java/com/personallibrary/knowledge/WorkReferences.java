package com.personallibrary.knowledge;

import java.util.ArrayList;
import io.swagger.v3.oas.annotations.media.Schema;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.personallibrary.knowledge.KnowledgeGraph.KnowledgeBook;
import com.personallibrary.processing.BookIndex;
import com.personallibrary.shared.BookId;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

/**
 * The works the author of a book refers to and the books of the library that refer to a book. A reference points back to
 * where the author mentions the work: every mention has the PDF page and, when the quoted words were found (exact), their
 * span in the book text, which the reader highlights; a mention that is not exact is the chunk the model pointed at.
 */
@Service
public class WorkReferences {

    /** The most references and mentions of one reference a reading returns. */
    public static final int MAX_REFERENCES = 300;
    public static final int MAX_MENTIONS = 20;

    /** @param exact the quoted words were found at this place; otherwise the place is the whole chunk it is in */
    public record ReferenceMention(int pdfPage, String quote, boolean exact, String sectionTitle, String headingPath,
            String readerPath) {
    }

    /**
     * @param resolution {@code RESOLVED} (a book of the library, {@code resolvedBook}), {@code NONE} (not in the
     *                   library) or {@code UNDECIDED} (the decision was not sure enough)
     */
    public record WorkReference(UUID id, String title, List<String> authors, @Schema(nullable = true) Integer year, String resolution,
            @Schema(nullable = true) KnowledgeBook resolvedBook, @Schema(nullable = true) Double confidence, List<ReferenceMention> mentions) {
    }

    /** A book that refers to this one: the work it names, as it names it, and where. */
    public record CitedBy(KnowledgeBook citingBook, String title, List<String> authors, @Schema(nullable = true) Integer year, List<ReferenceMention> mentions) {
    }

    private final JdbcClient jdbc;
    private final BookIndex index;

    WorkReferences(JdbcClient jdbc, BookIndex index) {
        this.jdbc = jdbc;
        this.index = index;
    }

    /** The works the book refers to, in the order of their first mention in the book. */
    public List<WorkReference> of(BookId bookId) {
        List<Object[]> rows = jdbc.sql("""
                SELECT r.id, r.title, r.authors, r.year, r.resolution, r.resolved_book_id, r.confidence
                FROM work_reference r WHERE r.citing_book_id = :id
                ORDER BY (SELECT min(m.char_start) FROM work_reference_mention m WHERE m.work_reference_id = r.id),
                         r.title, r.id LIMIT :limit""").param("id", bookId.value()).param("limit", MAX_REFERENCES)
                .query((rs, n) -> new Object[] {rs.getObject(1, UUID.class), rs.getString(2),
                        List.of((String[]) rs.getArray(3).getArray()), rs.getObject(4), rs.getString(5),
                        rs.getObject(6, UUID.class), rs.getObject(7)}).list();
        List<WorkReference> references = new ArrayList<>();
        for (Object[] row : rows) {
            UUID resolved = (UUID) row[5];
            @SuppressWarnings("unchecked")
            List<String> authors = (List<String>) row[2];
            references.add(new WorkReference((UUID) row[0], (String) row[1], authors, (Integer) row[3], (String) row[4],
                    resolved == null ? null : bookRef(resolved), (Double) row[6],
                    mentions((UUID) row[0], bookId.value())));
        }
        return references;
    }

    /** The books of the library that refer to this book, with the mentions in each. */
    public List<CitedBy> citedBy(BookId bookId) {
        List<Object[]> rows = jdbc.sql("""
                SELECT r.id, r.citing_book_id, r.title, r.authors, r.year FROM work_reference r
                WHERE r.resolved_book_id = :id ORDER BY r.citing_book_id, r.created_at, r.id LIMIT :limit""")
                .param("id", bookId.value()).param("limit", MAX_REFERENCES)
                .query((rs, n) -> new Object[] {rs.getObject(1, UUID.class), rs.getObject(2, UUID.class),
                        rs.getString(3), List.of((String[]) rs.getArray(4).getArray()), rs.getObject(5)}).list();
        List<CitedBy> cited = new ArrayList<>();
        Map<UUID, KnowledgeBook> refs = new LinkedHashMap<>();
        for (Object[] row : rows) {
            UUID citing = (UUID) row[1];
            @SuppressWarnings("unchecked")
            List<String> authors = (List<String>) row[3];
            cited.add(new CitedBy(refs.computeIfAbsent(citing, this::bookRef), (String) row[2], authors,
                    (Integer) row[4], mentions((UUID) row[0], citing)));
        }
        return cited;
    }

    private KnowledgeBook bookRef(UUID id) {
        return jdbc.sql("SELECT title, authors FROM book_card WHERE book_id = :id").param("id", id)
                .query((rs, n) -> new KnowledgeBook(id, rs.getString(1), List.of((String[]) rs.getArray(2).getArray())))
                .optional().orElse(new KnowledgeBook(id, "", List.of()));
    }

    private List<ReferenceMention> mentions(UUID reference, UUID citingBook) {
        long generation = index.chunkGeneration(new BookId(citingBook)).orElse(-1L);
        return jdbc.sql("""
                SELECT m.pdf_page, m.quote, m.exact, k.section_title, k.heading_path, m.text_generation, m.char_start,
                       m.char_end FROM work_reference_mention m LEFT JOIN chunk k ON k.id = m.chunk_id
                WHERE m.work_reference_id = :id ORDER BY m.char_start, m.id LIMIT :limit""").param("id", reference)
                .param("limit", MAX_MENTIONS).query((rs, n) -> {
                    boolean current = rs.getLong(6) == generation;
                    return new ReferenceMention(rs.getInt(1), rs.getString(2), rs.getBoolean(3), rs.getString(4),
                            rs.getString(5), KnowledgeGraph.readerPath(citingBook, rs.getInt(1),
                                    current ? rs.getLong(7) : null, current ? rs.getLong(8) : null, generation));
                }).list();
    }
}
