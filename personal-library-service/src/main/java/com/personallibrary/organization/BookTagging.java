package com.personallibrary.organization;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import com.personallibrary.catalog.BookService;
import com.personallibrary.catalog.BookStored;
import com.personallibrary.shared.ApiException;
import com.personallibrary.shared.BookId;

import org.springframework.context.event.EventListener;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The tags of books: what the owner attaches and removes, and (for the model's classification) assignments that
 * respect what the owner removed. The rules are in {@link BookTags}.
 */
@Service
public class BookTagging {

    public static final int TAG_MAX = 64;
    public static final int TAGS_MAX = 50;

    /**
     * A tag as the book shows it. {@code source} is {@code USER} when the owner attached the tag (even if the model
     * assigned it too), otherwise {@code MODEL}; {@code confidence} is the model's, null for owner tags.
     */
    public record AssignedTag(UUID id, String name, TagSource source, Double confidence) {
    }

    /** A tag the model proposes for a book. */
    public record ModelTag(String name, double confidence, UUID llmCallId) {
    }

    private final JdbcClient jdbc;
    private final TagDirectory directory;
    private final BookService books;
    private final CardFacetProjector facets;

    BookTagging(JdbcClient jdbc, TagDirectory directory, BookService books, CardFacetProjector facets) {
        this.jdbc = jdbc;
        this.directory = directory;
        this.books = books;
        this.facets = facets;
    }

    /** @throws ApiException {@code BOOK_NOT_FOUND} (404) */
    public List<AssignedTag> tagsOf(BookId bookId) {
        books.requireExists(bookId);
        return assigned(load(bookId.value()));
    }

    /**
     * Makes {@code names} the tags the book shows: names that are not shown yet become owner tags (new labels are
     * created with origin {@code USER}); shown tags that are not in {@code names} are removed (a model tag is
     * rejected, so it does not come back); the others stay as they are, with their source.
     *
     * @throws ApiException {@code BOOK_NOT_FOUND} (404), {@code TAG_INVALID} (400)
     */
    @Transactional
    public List<AssignedTag> replace(BookId bookId, List<String> names) {
        books.requireExists(bookId);
        Set<UUID> desired = directory.resolve(checked(names), TagSource.USER);
        BookTags current = load(bookId.value());
        Set<UUID> visible = current.visibleTagIds();
        BookTags next = current;
        for (UUID id : desired) {
            if (!visible.contains(id)) {
                next = next.withUserTag(id);
            }
        }
        for (UUID id : visible) {
            if (!desired.contains(id)) {
                next = next.without(id);
            }
        }
        save(bookId.value(), next);
        return assigned(next);
    }

    /**
     * Assigns tags the model identified. Unknown names become tags with origin {@code MODEL}. A tag the owner
     * removed from this book before is skipped.
     *
     * @throws ApiException {@code BOOK_NOT_FOUND} (404), {@code TAG_INVALID} (400)
     */
    @Transactional
    public void assignModelTags(BookId bookId, List<ModelTag> proposals) {
        books.requireExists(bookId);
        Map<String, ModelTag> byName = new HashMap<>();
        proposals.forEach(p -> byName.putIfAbsent(Tag.normalize(p.name()), p));
        List<String> names = checked(proposals.stream().map(ModelTag::name).toList());
        Set<UUID> ids = directory.resolve(names, TagSource.MODEL);
        Map<UUID, Tag> tags = new HashMap<>();
        directory.find(ids).forEach(t -> tags.put(t.id(), t));
        BookTags next = load(bookId.value());
        for (UUID id : ids) {
            ModelTag proposal = byName.get(tags.get(id).normalizedName());
            next = next.withModelTag(id, proposal.confidence(), proposal.llmCallId());
        }
        save(bookId.value(), next);
    }

    /** The owner's tags supplied with an upload, attached in the transaction that stores the book. */
    @EventListener
    void on(BookStored event) {
        if (event.userTags().isEmpty()) {
            return;
        }
        BookTags next = load(event.bookId().value());
        for (UUID id : directory.resolve(checked(event.userTags()), TagSource.USER)) {
            next = next.withUserTag(id);
        }
        save(event.bookId().value(), next);
    }

    private BookTags load(UUID bookId) {
        return BookTags.of(jdbc.sql("""
                SELECT tag_id, source, confidence, rejected_by_user, llm_call_id FROM book_tag WHERE book_id = :id""")
                .param("id", bookId)
                .query((rs, row) -> new BookTag(rs.getObject("tag_id", UUID.class),
                        TagSource.valueOf(rs.getString("source")), (Double) rs.getObject("confidence"),
                        rs.getBoolean("rejected_by_user"), rs.getObject("llm_call_id", UUID.class)))
                .list());
    }

    private void save(UUID bookId, BookTags tags) {
        jdbc.sql("DELETE FROM book_tag WHERE book_id = :id").param("id", bookId).update();
        for (BookTag row : tags.rows()) {
            jdbc.sql("""
                    INSERT INTO book_tag (book_id, tag_id, source, confidence, rejected_by_user, llm_call_id)
                    VALUES (:book, :tag, :source, :confidence, :rejected, :call)""")
                    .param("book", bookId).param("tag", row.tagId()).param("source", row.source().name())
                    .param("confidence", row.confidence()).param("rejected", row.rejectedByUser())
                    .param("call", row.llmCallId()).update();
        }
        facets.refresh(bookId);
    }

    private List<AssignedTag> assigned(BookTags tags) {
        Map<UUID, Tag> byId = new HashMap<>();
        directory.find(tags.rows().stream().map(BookTag::tagId).toList()).forEach(t -> byId.put(t.id(), t));
        Map<UUID, AssignedTag> result = new HashMap<>();
        for (BookTag row : tags.rows()) {
            if (row.rejectedByUser()) {
                continue;
            }
            AssignedTag candidate = new AssignedTag(row.tagId(), byId.get(row.tagId()).name(), row.source(),
                    row.confidence());
            result.merge(row.tagId(), candidate, (a, b) -> a.source() == TagSource.USER ? a : b);
        }
        return new ArrayList<>(result.values()).stream()
                .sorted(Comparator.comparing(AssignedTag::name, String.CASE_INSENSITIVE_ORDER)).toList();
    }

    /** Trimmed, non-blank names within the limits. */
    static List<String> checked(List<String> names) {
        Set<String> result = new LinkedHashSet<>();
        for (String name : names) {
            if (name == null || name.isBlank()) {
                continue;
            }
            String display = Tag.displayName(name);
            if (display.length() > TAG_MAX) {
                throw invalid("A tag has at most " + TAG_MAX + " characters");
            }
            result.add(display);
        }
        if (result.size() > TAGS_MAX) {
            throw invalid("A book has at most " + TAGS_MAX + " tags");
        }
        return List.copyOf(result);
    }

    static ApiException invalid(String message) {
        return new ApiException(HttpStatus.BAD_REQUEST, "TAG_INVALID", message);
    }
}
