package com.personallibrary.organization;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import com.personallibrary.catalog.BookService;
import com.personallibrary.catalog.BookStored;
import com.personallibrary.catalog.IdentificationRules;
import com.personallibrary.shared.ApiException;
import com.personallibrary.shared.BookId;

import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.event.EventListener;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import com.personallibrary.shared.SafeText;

/**
 * The tags of books, changed only by intent: the owner adds a tag, removes a tag or restores a tag they removed; the
 * model assigns tags it identified. Each operation touches the one tag it is about and nothing else, so a client that
 * works from an out-of-date list cannot undo what changed meanwhile. The rules are in {@link BookTags}; operations
 * on one book are serialised by {@link OrganizationLock}.
 *
 * <p>The limits of a tag name and of the tags of a book are those of {@link IdentificationRules}, which also checks
 * the tags that come with an upload.
 */
@Service
public class BookTagging {

    public static final int TAG_MAX = IdentificationRules.TAG_MAX;
    public static final int TAGS_MAX = IdentificationRules.TAGS_MAX;

    /**
     * A tag as the book shows it. {@code source} is {@code USER} when the owner attached the tag (even if the model
     * assigned it too), otherwise {@code MODEL}; {@code confidence} is the model's, null for owner tags.
     */
    public record AssignedTag(UUID id, String name, TagSource source, Double confidence, UUID llmCallId) {
    }

    /** A model tag the owner removed; it can be restored. */
    public record RejectedTag(UUID id, String name) {
    }

    /** The tags of a book: those it shows and the model tags the owner removed. */
    public record BookTagState(List<AssignedTag> tags, List<RejectedTag> rejected) {
    }

    /** A tag the model proposes for a book. */
    public record ModelTag(String name, double confidence, UUID llmCallId, String description) {

        public ModelTag(String name, double confidence, UUID llmCallId) {
            this(name, confidence, llmCallId, null);
        }
    }

    private final JdbcClient jdbc;
    private final TagDirectory directory;
    private final BookService books;
    private final CardFacetProjector facets;
    private final OrganizationLock lock;
    private final ApplicationEventPublisher events;

    BookTagging(JdbcClient jdbc, TagDirectory directory, BookService books, CardFacetProjector facets,
            OrganizationLock lock, ApplicationEventPublisher events) {
        this.events = events;
        this.jdbc = jdbc;
        this.directory = directory;
        this.books = books;
        this.facets = facets;
        this.lock = lock;
    }

    /** @throws ApiException {@code BOOK_NOT_FOUND} (404) */
    public BookTagState tagsOf(BookId bookId) {
        books.requireExists(bookId);
        return state(load(bookId.value()));
    }

    /**
     * The owner adds a tag by name; a name that is not in the vocabulary yet creates a tag with origin {@code USER}.
     * Nothing else changes: a model row of the same tag keeps its provenance and the tag stays visible.
     *
     * @throws ApiException {@code BOOK_NOT_FOUND} (404), {@code TAG_INVALID} (400)
     */
    @Transactional
    public BookTagState add(BookId bookId, String name) {
        books.requireExists(bookId);
        String display = checkedName(name);
        lock.lock(bookId.value());
        UUID tagId = directory.resolve(List.of(display), TagSource.USER).iterator().next();
        liftTombstones(List.of(display));
        BookTags before = load(bookId.value());
        BookTags after = before.withUserTag(tagId);
        if (after.visibleTagIds().size() > TAGS_MAX) {
            throw invalid("A book has at most " + TAGS_MAX + " tags");
        }
        save(bookId.value(), before, after);
        events.publishEvent(new OwnerTagAdded(bookId));
        return state(after);
    }

    /**
     * The owner removes a tag from the book: an owner tag is deleted; a model tag is rejected and stays rejected until
     * the owner restores it. A tag the book does not show is left as it is.
     *
     * @throws ApiException {@code BOOK_NOT_FOUND} (404)
     */
    @Transactional
    public BookTagState remove(BookId bookId, UUID tagId) {
        books.requireExists(bookId);
        lock.lock(bookId.value());
        BookTags before = load(bookId.value());
        BookTags after = before.without(tagId);
        save(bookId.value(), before, after);
        prune(List.of(tagId));
        return state(after);
    }

    /**
     * The owner takes back a model tag they removed. A tag that is not rejected is left as it is.
     *
     * @throws ApiException {@code BOOK_NOT_FOUND} (404)
     */
    @Transactional
    public BookTagState restore(BookId bookId, UUID tagId) {
        books.requireExists(bookId);
        lock.lock(bookId.value());
        BookTags before = load(bookId.value());
        BookTags after = before.restored(tagId);
        save(bookId.value(), before, after);
        return state(after);
    }

    /**
     * Assigns tags the model identified. Unknown names become tags with origin {@code MODEL}. A tag the owner
     * removed from this book before is skipped; tags the book shows already keep their provenance.
     *
     * @throws ApiException {@code BOOK_NOT_FOUND} (404), {@code TAG_INVALID} (400)
     */
    @Transactional
    public void assignModelTags(BookId bookId, List<ModelTag> proposals) {
        books.requireExists(bookId);
        Map<String, ModelTag> byName = new HashMap<>();
        proposals.forEach(p -> byName.putIfAbsent(Tag.normalize(p.name()), p));
        List<String> names = checked(proposals.stream().map(ModelTag::name).toList());
        lock.lock(bookId.value());
        Set<UUID> ids = directory.resolve(names, TagSource.MODEL);
        Map<UUID, Tag> tags = new HashMap<>();
        directory.find(ids).forEach(t -> tags.put(t.id(), t));
        BookTags before = load(bookId.value());
        BookTags after = before;
        for (UUID id : ids) {
            ModelTag proposal = byName.get(tags.get(id).normalizedName());
            after = after.withModelTag(id, proposal.confidence(), proposal.llmCallId());
        }
        save(bookId.value(), before, after);
    }

    /**
     * The result of a classification run: the model's tags of this book become exactly these (see
     * {@link BookTags#withModelTagsReplaced}). The proposals are in order of preference; what is decided here, under
     * the book's lock and from the rows as they are now (a model call takes minutes, the owner may have changed the
     * book meanwhile), is which of them may be assigned: a tag the owner removed from the book is never assigned again,
     * a tag the owner deleted from the vocabulary is not created again, and no more than the book has room for next to
     * the owner's tags. The tags the owner attached, and the model tags the owner removed, are never touched; unknown
     * names become tags with origin {@code MODEL}. A tag of the model that no book carries any more and the owner never
     * touched is removed from the vocabulary (see {@link #prune}). Running it twice with the same proposals changes
     * nothing.
     *
     * @throws ApiException {@code BOOK_NOT_FOUND} (404), {@code TAG_INVALID} (400)
     */
    @Transactional
    public void replaceModelTags(BookId bookId, List<ModelTag> proposals) {
        books.requireExists(bookId);
        lock.lock(bookId.value());
        BookTags before = load(bookId.value());
        long owners = before.rows().stream().filter(r -> r.source() == TagSource.USER && !r.rejectedByUser())
                .map(BookTag::tagId).distinct().count();
        int room = (int) Math.max(0, TAGS_MAX - owners);
        Set<String> deleted = deletedKeys(proposals.stream().map(ModelTag::name).toList());
        List<ModelTag> wanted = proposals.stream().filter(p -> !deleted.contains(Tag.normalize(p.name())))
                .limit(room).toList();
        Map<String, ModelTag> byName = new HashMap<>();
        wanted.forEach(p -> byName.putIfAbsent(Tag.normalize(p.name()), p));
        List<String> names = checked(wanted.stream().map(ModelTag::name).toList());
        Set<UUID> ids = directory.resolve(names, TagSource.MODEL);
        Map<UUID, Tag> tags = new HashMap<>();
        directory.find(ids).forEach(t -> tags.put(t.id(), t));
        List<BookTags.ModelAssignment> assignments = new ArrayList<>();
        for (UUID id : ids) {
            ModelTag proposal = byName.get(tags.get(id).normalizedName());
            if (proposal.description() != null && !proposal.description().isBlank()) {
                // a label the model introduced keeps the meaning it was proposed with; a label that has one is left
                jdbc.sql("UPDATE tag SET description = :d WHERE id = :id AND description IS NULL AND origin = 'MODEL'")
                        .param("d", shortDescription(proposal.description())).param("id", id).update();
            }
            assignments.add(new BookTags.ModelAssignment(id, proposal.confidence(), proposal.llmCallId()));
        }
        BookTags after = before.withModelTagsReplaced(assignments);
        save(bookId.value(), before, after);
        Set<UUID> dropped = new HashSet<>();
        before.rows().stream().filter(r -> r.source() == TagSource.MODEL).forEach(r -> dropped.add(r.tagId()));
        dropped.removeAll(after.rows().stream().map(BookTag::tagId).toList());
        prune(dropped);
    }

    /**
     * Removes the tags of the model that nothing refers to any more: origin {@code MODEL}, no row of any book (not
     * even a rejection, which the model must remember), never renamed or described by the owner, and not named in the
     * criteria of a collection. The model alone never makes a smart collection need attention, and a tag the owner
     * took any interest in stays.
     */
    void prune(java.util.Collection<UUID> tagIds) {
        for (UUID id : tagIds) {
            jdbc.sql("""
                    DELETE FROM tag t WHERE t.id = :id AND t.origin = 'MODEL' AND NOT t.owner_touched
                        AND NOT EXISTS (SELECT 1 FROM book_tag b WHERE b.tag_id = t.id)
                        AND NOT EXISTS (SELECT 1 FROM collection c WHERE c.criteria IS NOT NULL
                                        AND c.criteria::text LIKE '%' || t.id::text || '%')""")
                    .param("id", id).update();
        }
    }

    /** The folded names among these that the owner deleted from the vocabulary. */
    private Set<String> deletedKeys(List<String> names) {
        if (names.isEmpty()) {
            return Set.of();
        }
        List<String> keys = names.stream().map(Tag::normalize).distinct().toList();
        return new HashSet<>(jdbc.sql("SELECT normalized_name FROM tag_tombstone WHERE normalized_name = ANY (:keys)")
                .param("keys", keys.toArray(String[]::new)).query(String.class).list());
    }

    /** Creating a tag by the owner lifts the mark of an earlier deletion: the model may use the name again. */
    private void liftTombstones(List<String> names) {
        for (String name : names) {
            jdbc.sql("DELETE FROM tag_tombstone WHERE normalized_name = :key").param("key", Tag.normalize(name))
                    .update();
        }
    }

    /** The owner's tags supplied with an upload, attached in the transaction that stores the book. */
    @EventListener
    void on(BookStored event) {
        if (event.userTags().isEmpty()) {
            return;
        }
        lock.lock(event.bookId().value());
        liftTombstones(event.userTags());
        BookTags before = load(event.bookId().value());
        BookTags after = before;
        for (UUID id : directory.resolve(checked(event.userTags()), TagSource.USER)) {
            after = after.withUserTag(id);
        }
        save(event.bookId().value(), before, after);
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

    /** Writes the difference between two states, row by row, then refreshes the card. */
    private void save(UUID bookId, BookTags before, BookTags after) {
        if (before.rows().equals(after.rows())) {
            return;
        }
        Set<String> keptKeys = new HashSet<>();
        after.rows().forEach(r -> keptKeys.add(r.tagId() + "/" + r.source()));
        for (BookTag row : before.rows()) {
            if (!keptKeys.contains(row.tagId() + "/" + row.source())) {
                jdbc.sql("DELETE FROM book_tag WHERE book_id = :book AND tag_id = :tag AND source = :source")
                        .param("book", bookId).param("tag", row.tagId()).param("source", row.source().name())
                        .update();
            }
        }
        for (BookTag row : after.rows()) {
            if (!before.rows().contains(row)) {
                jdbc.sql("""
                        INSERT INTO book_tag (book_id, tag_id, source, confidence, rejected_by_user, llm_call_id)
                        VALUES (:book, :tag, :source, :confidence, :rejected, :call)
                        ON CONFLICT (book_id, tag_id, source) DO UPDATE SET confidence = EXCLUDED.confidence,
                            rejected_by_user = EXCLUDED.rejected_by_user, llm_call_id = EXCLUDED.llm_call_id""")
                        .param("book", bookId).param("tag", row.tagId()).param("source", row.source().name())
                        .param("confidence", row.confidence()).param("rejected", row.rejectedByUser())
                        .param("call", row.llmCallId()).update();
            }
        }
        facets.refresh(bookId);
    }

    private BookTagState state(BookTags tags) {
        Map<UUID, Tag> byId = new HashMap<>();
        directory.find(tags.rows().stream().map(BookTag::tagId).toList()).forEach(t -> byId.put(t.id(), t));
        Map<UUID, AssignedTag> shown = new HashMap<>();
        for (BookTag row : tags.rows()) {
            if (row.rejectedByUser()) {
                continue;
            }
            AssignedTag candidate = new AssignedTag(row.tagId(), byId.get(row.tagId()).name(), row.source(),
                    row.confidence(), row.llmCallId());
            shown.merge(row.tagId(), candidate, (a, b) -> a.source() == TagSource.USER ? a : b);
        }
        List<RejectedTag> rejected = new ArrayList<>();
        for (UUID id : tags.rejectedTagIds()) {
            rejected.add(new RejectedTag(id, byId.get(id).name()));
        }
        return new BookTagState(
                shown.values().stream().sorted(Comparator.comparing(AssignedTag::name, String.CASE_INSENSITIVE_ORDER))
                        .toList(),
                rejected.stream().sorted(Comparator.comparing(RejectedTag::name, String.CASE_INSENSITIVE_ORDER))
                        .toList());
    }

    private static String shortDescription(String text) {
        String d = Tag.displayName(text);
        return SafeText.cut(d, 300);
    }

    /** The display name of one tag, within the limit. */
    static String checkedName(String name) {
        String display = name == null ? "" : Tag.displayName(name);
        if (display.isEmpty()) {
            throw invalid("A tag needs a name");
        }
        if (display.length() > TAG_MAX) {
            throw invalid("A tag has at most " + TAG_MAX + " characters");
        }
        return display;
    }

    /** Trimmed, non-blank names within the limits. */
    static List<String> checked(List<String> names) {
        Set<String> result = new LinkedHashSet<>();
        for (String name : names) {
            if (name == null || Tag.displayName(name).isEmpty()) {
                continue;
            }
            result.add(checkedName(name));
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
