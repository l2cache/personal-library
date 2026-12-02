package com.personallibrary.organization;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import com.personallibrary.catalog.BookService;
import com.personallibrary.catalog.CatalogCriteria;
import com.personallibrary.catalog.CatalogSearch;
import com.personallibrary.catalog.CatalogSearch.Dangling;
import com.personallibrary.organization.CollectionMembership.Status;
import com.personallibrary.organization.internal.CollectionRepository;
import com.personallibrary.shared.ApiException;
import com.personallibrary.shared.BookId;

import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Creating, changing and deleting collections, and putting books into manual ones and ordering them. What a
 * collection holds is answered by {@link CollectionMembership}. The positions of a manual collection are 0, 1, 2, ...
 * without gaps; every change of its books (and its deletion) takes the collection's lock first, so concurrent changes
 * run one after the other and the checks that follow see a stable collection.
 */
@Service
public class CollectionService {

    /**
     * A collection as the owner sees it.
     *
     * @param criteria    the readable criteria of a smart collection, null otherwise
     * @param rawCriteria the stored JSON of a smart collection whose criteria are {@link CollectionState#UNREADABLE}
     * @param problem     why they cannot be read
     * @param bookCount   books it holds now: 0 unless {@code state} is {@link CollectionState#OK}
     * @param dangling    the references of the criteria that no longer exist ({@link CollectionState#NEEDS_ATTENTION})
     */
    public record CollectionView(UUID id, long version, String name, String description, CollectionKind kind,
            CollectionState state, CatalogCriteria criteria, String rawCriteria, String problem, long bookCount,
            Dangling dangling, Instant createdAt, Instant updatedAt) {
    }

    /** A manual collection that holds a book. */
    public record CollectionRef(UUID id, String name) {
    }

    private final CollectionRepository collections;
    private final CollectionMembership membership;
    private final CatalogSearch search;
    private final JdbcClient jdbc;
    private final BookService books;
    private final OrganizationLock lock;

    CollectionService(CollectionRepository collections, CollectionMembership membership, CatalogSearch search,
            JdbcClient jdbc, BookService books, OrganizationLock lock) {
        this.collections = collections;
        this.membership = membership;
        this.search = search;
        this.jdbc = jdbc;
        this.books = books;
        this.lock = lock;
    }

    private static CollectionView view(BookCollection c, Status status, long count) {
        StoredCriteria stored = c.storedCriteria();
        boolean unreadable = stored != null && !stored.readable();
        return new CollectionView(c.id(), c.version(), c.name(), c.description(), c.kind(), status.state(),
                c.criteria(), unreadable ? stored.json() : null, unreadable ? stored.problem() : null, count,
                status.dangling(), c.createdAt(), c.updatedAt());
    }

    private CollectionView view(BookCollection c) {
        Status status = membership.status(c);
        return view(c, status, membership.counts(List.of(c), Map.of(c.id(), status)).get(c.id()));
    }

    /**
     * All collections by name; {@code kind} null for both kinds. The states are resolved for all of them together
     * (one reference check per kind of reference) and the counts of manual collections in one statement, so the cost
     * grows with the number of smart collections only by one count each.
     */
    public List<CollectionView> list(CollectionKind kind) {
        List<BookCollection> all = collections.findAll().stream().filter(c -> kind == null || c.kind() == kind)
                .sorted(Comparator.comparing(BookCollection::normalizedName)).toList();
        Map<UUID, Status> statuses = membership.statuses(all);
        Map<UUID, Long> counts = membership.counts(all, statuses);
        return all.stream().map(c -> view(c, statuses.get(c.id()), counts.get(c.id()))).toList();
    }

    /** @throws ApiException {@code COLLECTION_NOT_FOUND} (404) */
    public CollectionView get(UUID id) {
        return view(membership.require(id));
    }

    /** @throws ApiException {@code COLLECTION_INVALID} (400), {@code COLLECTION_EXISTS} (409) */
    @Transactional
    public CollectionView createManual(String name, String description) {
        return view(save(BookCollection.manual(name, description)));
    }

    /**
     * @param criteria what the collection follows; must filter something and refer only to existing tags, authors and
     *                 categories
     * @throws ApiException {@code COLLECTION_INVALID}, {@code CRITERIA_REFERENCE_UNKNOWN} (400),
     *                      {@code COLLECTION_EXISTS} (409)
     */
    @Transactional
    public CollectionView createSmart(String name, String description, CatalogCriteria criteria) {
        BookCollection collection = BookCollection.smart(name, description, criteria);
        checkReferences(criteria);
        return view(save(collection));
    }

    /**
     * Changes what is given; null leaves a field, an empty description clears it. New criteria replace the old ones
     * whatever state the collection is in, so this is also how an owner repairs a collection that needs attention or
     * whose criteria are unreadable.
     *
     * @param expectedVersion the version the client saw ({@code If-Match}), null to skip the check
     * @throws ApiException {@code COLLECTION_NOT_FOUND}, {@code COLLECTION_INVALID}, {@code CRITERIA_REFERENCE_UNKNOWN},
     *                      {@code COLLECTION_EXISTS}, {@code COLLECTION_NOT_SMART} (criteria for a manual collection),
     *                      {@code COLLECTION_VERSION_CONFLICT} (412), {@code COLLECTION_CONFLICT}
     */
    @Transactional
    public CollectionView update(UUID id, Long expectedVersion, String name, String description,
            CatalogCriteria criteria) {
        BookCollection c = membership.require(id);
        if (expectedVersion != null && !expectedVersion.equals(c.version())) {
            throw new ApiException(HttpStatus.PRECONDITION_FAILED, "COLLECTION_VERSION_CONFLICT",
                    "The collection was changed since you loaded it (version " + c.version() + ")");
        }
        if (name != null) {
            c = c.renamed(name);
        }
        if (description != null) {
            c = c.described(description);
        }
        if (criteria != null) {
            c = c.withCriteria(criteria);
            checkReferences(criteria);
        }
        return view(save(c));
    }

    /** Deletes the collection (a manual one forgets its list); books are never deleted. */
    @Transactional
    public void delete(UUID id) {
        lock.lockCollection(id);
        membership.require(id);
        collections.deleteById(id);
    }

    /**
     * A tag was merged into another (renamed onto its name): every saved criterion that named the merged tag now names
     * the survivor, so the collections keep following the books instead of needing attention. Called in the
     * transaction of the merge.
     */
    @Transactional
    void tagMerged(UUID merged, UUID survivor) {
        List<UUID> ids = jdbc.sql("SELECT id FROM collection WHERE kind = 'SMART' AND criteria::text LIKE :like")
                .param("like", "%" + merged + "%").query(UUID.class).list();
        for (UUID id : ids) {
            BookCollection c = membership.require(id);
            CatalogCriteria old = c.criteria();
            if (old == null || !old.tagIds().contains(merged)) {
                continue;
            }
            Set<UUID> tags = new HashSet<>(old.tagIds());
            tags.remove(merged);
            tags.add(survivor);
            collections.save(c.withCriteria(new CatalogCriteria(old.version(), old.text(), old.authorIds(), tags,
                    old.categoryIds(), old.readingStatuses(), old.favorite(), old.languages(), old.yearFrom(),
                    old.yearTo(), old.indexingStatuses())));
        }
    }

    private void checkReferences(CatalogCriteria criteria) {
        Dangling unknown = search.resolve(criteria).dangling();
        if (!unknown.isEmpty()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "CRITERIA_REFERENCE_UNKNOWN",
                    "The criteria refer to authors, tags or categories that do not exist",
                    Map.of("authorIds", unknown.authorIds().stream().map(UUID::toString).toList(), "tagIds",
                            unknown.tagIds().stream().map(UUID::toString).toList(), "categoryIds",
                            unknown.categoryIds().stream().map(UUID::toString).toList()));
        }
    }

    private BookCollection save(BookCollection collection) {
        try {
            return collections.save(collection);
        } catch (DuplicateKeyException e) {
            throw new ApiException(HttpStatus.CONFLICT, "COLLECTION_EXISTS",
                    "A collection named '" + collection.name() + "' exists already");
        } catch (OptimisticLockingFailureException e) {
            throw new ApiException(HttpStatus.CONFLICT, "COLLECTION_CONFLICT",
                    "The collection was changed meanwhile; try again");
        }
    }

    /** The manual collections that hold the book, by name. */
    public List<CollectionRef> collectionsOf(BookId bookId) {
        books.requireExists(bookId);
        return jdbc.sql("""
                SELECT c.id, c.name FROM collection_book cb JOIN collection c ON c.id = cb.collection_id
                WHERE cb.book_id = :book ORDER BY c.normalized_name""").param("book", bookId.value())
                .query((rs, row) -> new CollectionRef(rs.getObject(1, UUID.class), rs.getString(2))).list();
    }

    /** The manual collections that hold each of the books, by name, in one statement; a book in none has no entry. */
    public java.util.Map<UUID, List<CollectionRef>> collectionsOf(java.util.Collection<UUID> bookIds) {
        java.util.Map<UUID, List<CollectionRef>> result = new java.util.HashMap<>();
        if (bookIds.isEmpty()) {
            return result;
        }
        jdbc.sql("""
                SELECT cb.book_id, c.id, c.name FROM collection_book cb JOIN collection c ON c.id = cb.collection_id
                WHERE cb.book_id = ANY (:books) ORDER BY c.normalized_name""").param("books", bookIds.toArray(UUID[]::new))
                .query((rs, row) -> {
                    result.computeIfAbsent(rs.getObject(1, UUID.class), k -> new java.util.ArrayList<>())
                            .add(new CollectionRef(rs.getObject(2, UUID.class), rs.getString(3)));
                    return null;
                }).list();
        return result;
    }

    /**
     * Puts the book into a manual collection, or moves it inside. Without {@code position} a new book goes to the end
     * and a member stays where it is; with one (0 is first, a position past the end means last) the book is placed
     * there. Idempotent. Only catalog-ready books can be collected: every member then has a card, so positions mean
     * the same in the stored order and in the listed one.
     *
     * @throws ApiException {@code COLLECTION_NOT_FOUND}, {@code BOOK_NOT_FOUND} (404), {@code COLLECTION_NOT_MANUAL},
     *                      {@code BOOK_NOT_CATALOGUED} (409), {@code COLLECTION_INVALID} (400, negative position)
     */
    @Transactional
    public CollectionView add(UUID collectionId, BookId bookId, Integer position) {
        if (position != null && position < 0) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "COLLECTION_INVALID", "A position must not be negative");
        }
        lock.lockCollection(collectionId);
        BookCollection c = requireManual(collectionId);
        books.requireExists(bookId);
        boolean catalogued = jdbc.sql("SELECT EXISTS (SELECT 1 FROM book_card WHERE book_id = :b)")
                .param("b", bookId.value()).query(Boolean.class).single();
        if (!catalogued) {
            throw new ApiException(HttpStatus.CONFLICT, "BOOK_NOT_CATALOGUED",
                    "The book is not in the catalog yet, so it cannot be put into a collection");
        }
        List<UUID> order = order(collectionId);
        boolean member = order.remove(bookId.value());
        if (member && position == null) {
            return view(c);
        }
        int at = position == null ? order.size() : Math.min(position, order.size());
        order.add(at, bookId.value());
        if (!member) {
            try {
                jdbc.sql("INSERT INTO collection_book (collection_id, book_id, position) VALUES (:c, :b, :p)")
                        .param("c", collectionId).param("b", bookId.value()).param("p", order.size() - 1).update();
            } catch (DataIntegrityViolationException e) {
                // the collection is locked and was just read, so the book is what vanished
                throw new ApiException(HttpStatus.NOT_FOUND, "BOOK_NOT_FOUND", "There is no book " + bookId.value());
            }
        }
        renumber(collectionId, order);
        return view(c);
    }

    /**
     * Takes the book out of a manual collection; a book that is not in it is left as it is.
     *
     * @throws ApiException {@code COLLECTION_NOT_FOUND} (404), {@code COLLECTION_NOT_MANUAL} (409)
     */
    @Transactional
    public CollectionView remove(UUID collectionId, BookId bookId) {
        lock.lockCollection(collectionId);
        BookCollection c = requireManual(collectionId);
        int removed = jdbc.sql("DELETE FROM collection_book WHERE collection_id = :c AND book_id = :b")
                .param("c", collectionId).param("b", bookId.value()).update();
        if (removed > 0) {
            renumber(collectionId, order(collectionId));
        }
        return view(c);
    }

    private BookCollection requireManual(UUID id) {
        BookCollection c = membership.require(id);
        if (c.kind() != CollectionKind.MANUAL) {
            throw new ApiException(HttpStatus.CONFLICT, "COLLECTION_NOT_MANUAL",
                    "The books of a smart collection are decided by its criteria; they cannot be added or removed");
        }
        return c;
    }

    private List<UUID> order(UUID collectionId) {
        return new ArrayList<>(jdbc.sql("SELECT book_id FROM collection_book WHERE collection_id = :c ORDER BY position")
                .param("c", collectionId).query(UUID.class).list());
    }

    /** Writes positions 0..n-1 for the given order, touching only rows whose position changes. */
    private void renumber(UUID collectionId, List<UUID> order) {
        for (int i = 0; i < order.size(); i++) {
            jdbc.sql("UPDATE collection_book SET position = :p WHERE collection_id = :c AND book_id = :b"
                    + " AND position <> :p").param("p", i).param("c", collectionId).param("b", order.get(i)).update();
        }
    }
}
