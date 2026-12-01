package com.personallibrary.knowledge;

import java.time.Instant;
import io.swagger.v3.oas.annotations.media.Schema;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import com.personallibrary.processing.BookIndex;
import com.personallibrary.shared.ApiException;
import com.personallibrary.shared.BookId;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

/**
 * Read access to the knowledge graph that {@code LINK_KNOWLEDGE} wrote and to the readiness of books for discovery: the
 * concepts of the library with where each book speaks of them, the relations between concepts, what the extraction read
 * and could not read of a book, and what it cost. Only the mentions of the text generation a book has now are served as
 * places in the reader (a mention of text that was extracted again keeps its statement but has no place).
 */
@Service
public class KnowledgeGraph {

    /** The most concepts a book overview, a concept's books and mentions, and a concept list show. */
    public static final int MAX_CONCEPTS = 100;
    public static final int MAX_MENTIONS = 10;
    public static final int MAX_LIST = 200;

    /** @param readerPath opens the reader at the mention; null when the book's text was extracted again since */
    public record ConceptMention(String kind, String statement, int pdfPage, String sectionTitle, String headingPath,
            String readerPath) {
    }

    public record KnowledgeBook(UUID id, String title, List<String> authors) {
    }

    public record ConceptBook(KnowledgeBook book, int mentions, List<ConceptMention> examples) {
    }

    public record RelatedConcept(UUID id, String name, String type, boolean outgoing, UUID bookId, String bookTitle) {
    }

    /** One concept of the library: names, the books that speak of it and how, and its relations to other concepts. */
    public record ConceptDetail(UUID id, String name, String description, List<String> aliases,
            List<ConceptBook> books, List<RelatedConcept> relations) {
    }

    public record ConceptLine(UUID id, String name, String description, int books, int mentions) {
    }

    public record SharedWith(UUID bookId, String title, int mentions) {
    }

    /** A concept as a book has it: how often and how it is mentioned, one example, and the other books that have it. */
    public record BookConcept(UUID id, String name, String description, int mentions, Map<String, Integer> kinds,
            @Schema(nullable = true) ConceptMention example, List<SharedWith> alsoIn) {
    }

    /**
     * @param ready the book is ready for discovery on its current text
     * @param gaps  parts of the book the extraction could not read when it became ready
     * @param skipped parts left unread because the book has more parts than the extraction reads ({@code parts}: all the
     *              parts it was cut into); the book is {@code partial} when either is above zero
     */
    public record DiscoveryReadiness(boolean ready, @Schema(nullable = true) Instant readyAt, @Schema(nullable = true) String space,
            @Schema(nullable = true) Long textGeneration, int gaps, int skipped, int parts, boolean partial) {
    }

    public record KnowledgeCounts(int concepts, int conceptsInOtherBooks, int mentions, int relations, int references,
            int resolvedReferences, int citedBy, int overlappingBooks, int overlappingSections) {
    }

    /** A part of the book that was not read (a gap, or skipped on purpose). */
    public record UnreadPart(int ordinal, String title, String status, String reason, int chars) {
    }

    public record KnowledgeExtraction(int parts, int read, int gaps, int skipped, List<UnreadPart> unread) {
    }

    /** The model calls the book's knowledge stages made, by purpose (one row of the call log per vendor request). */
    public record KnowledgeCost(int modelCalls, Map<String, Integer> byPurpose) {
    }

    public record BookKnowledge(DiscoveryReadiness readiness, KnowledgeCounts counts, KnowledgeExtraction extraction, KnowledgeCost cost,
            List<BookConcept> concepts) {
    }

    private final JdbcClient jdbc;
    private final BookIndex index;

    KnowledgeGraph(JdbcClient jdbc, BookIndex index) {
        this.jdbc = jdbc;
        this.index = index;
    }

    // ------------------------------------------------------------------------------------------ readiness

    /** Whether the book is ready for discovery on the text it has now. */
    public boolean discoveryReady(BookId bookId) {
        return readiness(bookId).ready();
    }

    public DiscoveryReadiness readiness(BookId bookId) {
        Optional<Long> generation = index.chunkGeneration(bookId);
        return jdbc.sql("SELECT ready_at, space_key, text_generation, gaps, skipped, parts FROM"
                + " book_discovery_readiness WHERE book_id = :id").param("id", bookId.value()).query((rs, n) -> new DiscoveryReadiness(
                        generation.isPresent() && generation.get() == rs.getLong(3),
                        rs.getObject(1, java.time.OffsetDateTime.class).toInstant(), rs.getString(2), rs.getLong(3),
                        rs.getInt(4), rs.getInt(5), rs.getInt(6), rs.getInt(4) > 0 || rs.getInt(5) > 0))
                .optional().orElse(new DiscoveryReadiness(false, null, null, null, 0, 0, 0, false));
    }

    /** A book that is ready for discovery and how completely it was read ({@code readiness.ready()} is true). */
    public record ReadyBook(UUID bookId, DiscoveryReadiness readiness) {
    }

    /**
     * The books that are ready for discovery on their current text with their readiness, in the order they became ready,
     * in one query (the readiness of each book is the stored one; it counts only while the book's chunk set is of the same
     * text generation).
     */
    public List<ReadyBook> readyBooks() {
        return jdbc.sql("""
                SELECT r.book_id, r.ready_at, r.space_key, r.text_generation, r.gaps, r.skipped, r.parts
                FROM book_discovery_readiness r JOIN chunk_set cs ON cs.book_id = r.book_id
                    AND cs.text_generation = r.text_generation ORDER BY r.ready_at, r.book_id""")
                .query((rs, n) -> new ReadyBook(rs.getObject(1, UUID.class), new DiscoveryReadiness(true,
                        rs.getObject(2, java.time.OffsetDateTime.class).toInstant(), rs.getString(3), rs.getLong(4),
                        rs.getInt(5), rs.getInt(6), rs.getInt(7), rs.getInt(5) > 0 || rs.getInt(6) > 0))).list();
    }

    /** The books that are ready for discovery on their current text, in the order they became ready. */
    public List<UUID> discoveryReadyBooks() {
        return jdbc.sql("""
                SELECT r.book_id FROM book_discovery_readiness r JOIN chunk_set cs ON cs.book_id = r.book_id
                    AND cs.text_generation = r.text_generation ORDER BY r.ready_at, r.book_id""").query(UUID.class)
                .list();
    }

    // ---------------------------------------------------------------------------------------------- concept

    /**
     * @throws ApiException {@code CONCEPT_NOT_FOUND} (404)
     */
    public ConceptDetail concept(UUID id) {
        Object[] head = jdbc.sql("SELECT name, description FROM concept WHERE id = :id").param("id", id)
                .query((rs, n) -> new Object[] {rs.getString(1), rs.getString(2)}).optional()
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "CONCEPT_NOT_FOUND", "No concept " + id));
        List<String> aliases = jdbc.sql("SELECT alias FROM concept_alias WHERE concept_id = :id ORDER BY alias")
                .param("id", id).query(String.class).list();
        List<ConceptBook> books = new ArrayList<>();
        List<Object[]> perBook = jdbc.sql("""
                SELECT m.book_id, count(*) FROM concept_mention m WHERE m.concept_id = :id GROUP BY m.book_id
                ORDER BY count(*) DESC, m.book_id LIMIT :limit""").param("id", id).param("limit", MAX_CONCEPTS)
                .query((rs, n) -> new Object[] {rs.getObject(1, UUID.class), rs.getInt(2)}).list();
        for (Object[] row : perBook) {
            UUID book = (UUID) row[0];
            books.add(new ConceptBook(bookRef(book), (Integer) row[1], mentions(book, id, MAX_MENTIONS)));
        }
        List<RelatedConcept> relations = jdbc.sql("""
                SELECT o.id, o.name, r.type, r.from_concept_id = :id, r.book_id, bc.title
                FROM concept_relation r
                JOIN concept o ON o.id = CASE WHEN r.from_concept_id = :id THEN r.to_concept_id ELSE r.from_concept_id END
                LEFT JOIN book_card bc ON bc.book_id = r.book_id
                WHERE r.from_concept_id = :id OR r.to_concept_id = :id ORDER BY r.type, o.name, r.book_id LIMIT :limit""")
                .param("id", id).param("limit", MAX_LIST).query((rs, n) -> new RelatedConcept(
                        rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), rs.getBoolean(4),
                        rs.getObject(5, UUID.class), rs.getString(6))).list();
        return new ConceptDetail(id, (String) head[0], (String) head[1], aliases, books, relations);
    }

    /**
     * Concepts of the library, those spoken of in most books first. {@code shared}: only concepts of at least two books;
     * {@code query}: names or aliases that contain the text.
     */
    public List<ConceptLine> concepts(boolean shared, String query, int limit) {
        String like = query == null || query.isBlank() ? null : "%" + Concepts.escapeLike(query.strip()
                .toLowerCase(java.util.Locale.ROOT)) + "%";
        return jdbc.sql("""
                SELECT c.id, c.name, c.description, count(DISTINCT m.book_id), count(m.id)
                FROM concept c JOIN concept_mention m ON m.concept_id = c.id
                WHERE (CAST(:like AS text) IS NULL OR lower(c.name) LIKE :like ESCAPE '\\'
                       OR EXISTS (SELECT 1 FROM concept_alias a WHERE a.concept_id = c.id AND lower(a.alias) LIKE :like
                                  ESCAPE '\\'))
                GROUP BY c.id HAVING (NOT :shared OR count(DISTINCT m.book_id) >= 2)
                ORDER BY count(DISTINCT m.book_id) DESC, count(m.id) DESC, c.name, c.id LIMIT :limit""")
                .param("like", like).param("shared", shared).param("limit", Math.max(1, Math.min(limit, MAX_LIST)))
                .query((rs, n) -> new ConceptLine(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3),
                        rs.getInt(4), rs.getInt(5))).list();
    }

    // ------------------------------------------------------------------------------------------------- book

    /** What the knowledge stages made of the book and what they cost; empty counts for a book not read yet. */
    public BookKnowledge book(BookId bookId) {
        UUID id = bookId.value();
        DiscoveryReadiness readiness = readiness(bookId);
        long generation = index.chunkGeneration(bookId).orElse(-1L);
        int concepts = count("SELECT count(DISTINCT concept_id) FROM concept_mention WHERE book_id = :id", id);
        int others = count("""
                SELECT count(*) FROM (SELECT m.concept_id FROM concept_mention m WHERE m.book_id = :id
                    AND EXISTS (SELECT 1 FROM concept_mention o WHERE o.concept_id = m.concept_id AND o.book_id <> :id)
                    GROUP BY m.concept_id) x""", id);
        int mentions = count("SELECT count(*) FROM concept_mention WHERE book_id = :id", id);
        int relations = count("SELECT count(*) FROM concept_relation WHERE book_id = :id", id);
        int references = count("SELECT count(*) FROM work_reference WHERE citing_book_id = :id", id);
        int resolved = count("SELECT count(*) FROM work_reference WHERE citing_book_id = :id AND resolved_book_id IS NOT"
                + " NULL", id);
        int citedBy = count("SELECT count(DISTINCT citing_book_id) FROM work_reference WHERE resolved_book_id = :id", id);
        int overlapBooks = count("SELECT count(*) FROM book_overlap WHERE book_a = :id OR book_b = :id", id);
        int overlapSections = count("SELECT count(*) FROM section_overlap WHERE book_a = :id OR book_b = :id", id);
        List<UnreadPart> unread = jdbc.sql("""
                SELECT ordinal, title, status, reason, chars FROM knowledge_extraction
                WHERE book_id = :id AND status <> 'DONE' ORDER BY ordinal LIMIT :limit""").param("id", id)
                .param("limit", MAX_LIST).query((rs, n) -> new UnreadPart(rs.getInt(1), rs.getString(2), rs.getString(3),
                        rs.getString(4), rs.getInt(5))).list();
        int parts = count("SELECT count(*) FROM knowledge_extraction WHERE book_id = :id", id);
        int read = count("SELECT count(*) FROM knowledge_extraction WHERE book_id = :id AND status = 'DONE'", id);
        int gaps = count("SELECT count(*) FROM knowledge_extraction WHERE book_id = :id AND status = 'GAP'", id);
        Map<String, Integer> byPurpose = new LinkedHashMap<>();
        jdbc.sql("""
                SELECT purpose, count(*) FROM llm_call WHERE book_id = :id AND purpose IN ('EXTRACT_KNOWLEDGE',
                    'LINK_CONCEPTS', 'LINK_CONCEPT_VECTORS', 'RESOLVE_REFERENCES', 'OVERLAP_CONFIRM')
                GROUP BY purpose ORDER BY purpose""").param("id", id)
                .query((rs, n) -> byPurpose.put(rs.getString(1), rs.getInt(2))).list();
        List<BookConcept> top = new ArrayList<>();
        List<Object[]> rows = jdbc.sql("""
                SELECT c.id, c.name, c.description, count(*) FROM concept_mention m JOIN concept c ON c.id = m.concept_id
                WHERE m.book_id = :id GROUP BY c.id ORDER BY count(*) DESC, c.name, c.id LIMIT :limit""")
                .param("id", id).param("limit", MAX_CONCEPTS).query((rs, n) -> new Object[] {
                        rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), rs.getInt(4)}).list();
        for (Object[] row : rows) {
            UUID concept = (UUID) row[0];
            Map<String, Integer> kinds = new LinkedHashMap<>();
            jdbc.sql("SELECT kind, count(*) FROM concept_mention WHERE book_id = :b AND concept_id = :c GROUP BY kind"
                    + " ORDER BY kind").param("b", id).param("c", concept)
                    .query((rs, n) -> kinds.put(rs.getString(1), rs.getInt(2))).list();
            List<ConceptMention> example = mentions(id, concept, 1);
            List<SharedWith> also = jdbc.sql("""
                    SELECT m.book_id, bc.title, count(*) FROM concept_mention m LEFT JOIN book_card bc ON bc.book_id =
                        m.book_id WHERE m.concept_id = :c AND m.book_id <> :b GROUP BY m.book_id, bc.title
                    ORDER BY count(*) DESC, m.book_id LIMIT 20""").param("c", concept).param("b", id)
                    .query((rs, n) -> new SharedWith(rs.getObject(1, UUID.class), rs.getString(2), rs.getInt(3))).list();
            top.add(new BookConcept(concept, (String) row[1], (String) row[2], (Integer) row[3], kinds,
                    example.isEmpty() ? null : example.get(0), also));
        }
        return new BookKnowledge(readiness, new KnowledgeCounts(concepts, others, mentions, relations, references, resolved,
                citedBy, overlapBooks, overlapSections), new KnowledgeExtraction(parts, read, gaps, parts - read - gaps, unread),
                new KnowledgeCost(byPurpose.values().stream().mapToInt(i -> i).sum(), byPurpose), top);
    }

    private int count(String sql, UUID id) {
        return jdbc.sql(sql).param("id", id).query(Integer.class).single();
    }

    private KnowledgeBook bookRef(UUID id) {
        return jdbc.sql("SELECT title, authors FROM book_card WHERE book_id = :id").param("id", id)
                .query((rs, n) -> new KnowledgeBook(id, rs.getString(1), List.of((String[]) rs.getArray(2).getArray())))
                .optional().orElse(new KnowledgeBook(id, "", List.of()));
    }

    /** The mentions of a concept in a book, the first in the book first. */
    private List<ConceptMention> mentions(UUID book, UUID concept, int limit) {
        long generation = index.chunkGeneration(new BookId(book)).orElse(-1L);
        return jdbc.sql("""
                SELECT m.kind, m.statement, m.pdf_page, k.section_title, k.heading_path, m.text_generation,
                       m.char_start, m.char_end
                FROM concept_mention m LEFT JOIN chunk k ON k.id = m.chunk_id
                WHERE m.book_id = :b AND m.concept_id = :c ORDER BY m.char_start, m.id LIMIT :limit""")
                .param("b", book).param("c", concept).param("limit", limit)
                .query((rs, n) -> new ConceptMention(rs.getString(1), rs.getString(2), rs.getInt(3), rs.getString(4),
                        rs.getString(5), readerPath(book, rs.getInt(3), rs.getLong(6) == generation ? rs.getLong(7) : null,
                                rs.getLong(6) == generation ? rs.getLong(8) : null, generation))).list();
    }

    /**
     * The route of the reader at a page and, when the span is of the book's current text, with that span highlighted:
     * {@code /books/{id}/read?page=<PDF page, 1-based>&hl=<start>-<end>&gen=<text generation>} (characters are Unicode
     * code points of the book text, end exclusive).
     */
    public static String readerPath(UUID bookId, int pdfPage, Long charStart, Long charEnd, long generation) {
        StringBuilder path = new StringBuilder("/books/").append(bookId).append("/read?page=").append(pdfPage);
        if (charStart != null && charEnd != null) {
            path.append("&hl=").append(charStart).append('-').append(charEnd).append("&gen=").append(generation);
        }
        return path.toString();
    }
}
