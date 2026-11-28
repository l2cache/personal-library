package com.personallibrary.organization;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;

import com.personallibrary.catalog.BookService;
import com.personallibrary.catalog.CatalogCriteria;
import com.personallibrary.catalog.CatalogSearch.Dangling;
import com.personallibrary.organization.internal.CollectionRepository;
import com.personallibrary.shared.ApiException;
import com.personallibrary.shared.BookId;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Creating, changing and deleting collections, and putting books into manual ones and ordering them. What a
 * collection holds is answered by {@link CollectionMembership}. The positions of a manual collection are 0, 1, 2, ...
 * without gaps; every change of its books takes the collection's lock, so concurrent changes run one after the other.
 */
@Service
public class CollectionService {

    /**
     * A collection as the owner sees it. {@code criteria} is null for a manual collection; {@code dangling} lists the
     * references of a smart collection's criteria that no longer exist (they are ignored when it is evaluated).
     */
    public record CollectionView(UUID id, String name, String description, CollectionKind kind,
            CatalogCriteria criteria, long bookCount, Dangling dangling, Instant createdAt, Instant updatedAt) {
    }

    /** A manual collection that holds a book. */
    public record CollectionRef(UUID id, String name) {
    }

    private final CollectionRepository collections;
    private final CollectionMembership membership;
    private final JdbcClient jdbc;
    private final BookService books;
    private final OrganizationLock lock;

    CollectionService(CollectionRepository collections, CollectionMembership membership, JdbcClient jdbc,
            BookService books, OrganizationLock lock) {
        this.collections = collections;
        this.membership = membership;
        this.jdbc = jdbc;
        this.books = books;
        this.lock = lock;
    }

    private CollectionView view(BookCollection c) {
        return new CollectionView(c.id(), c.name(), c.description(), c.kind(), c.criteria(), membership.count(c),
                membership.dangling(c), c.createdAt(), c.updatedAt());
    }

    /** All collections by name; {@code kind} null for both kinds. */
    public List<CollectionView> list(CollectionKind kind) {
        return collections.findAll().stream().filter(c -> kind == null || c.kind() == kind)
                .sorted(Comparator.comparing(BookCollection::normalizedName)).map(this::view).toList();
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
     * @param criteria what the collection follows; must filter something
     * @throws ApiException {@code COLLECTION_INVALID} (400), {@code COLLECTION_EXISTS} (409)
     */
    @Transactional
    public CollectionView createSmart(String name, String description, CatalogCriteria criteria) {
        return view(save(BookCollection.smart(name, description, criteria)));
    }

    /**
     * Changes what is given; null leaves a field, an empty description clears it.
     *
     * @throws ApiException {@code COLLECTION_NOT_FOUND}, {@code COLLECTION_INVALID}, {@code COLLECTION_EXISTS},
     *                      {@code COLLECTION_NOT_SMART} (criteria for a manual collection), {@code COLLECTION_CONFLICT}
     */
    @Transactional
    public CollectionView update(UUID id, String name, String description, CatalogCriteria criteria) {
        BookCollection c = membership.require(id);
        if (name != null) {
            c = c.renamed(name);
        }
        if (description != null) {
            c = c.described(description);
        }
        if (criteria != null) {
            c = c.withCriteria(criteria);
        }
        return view(save(c));
    }

    /** Deletes the collection (a manual one forgets its list); books are never deleted. */
    @Transactional
    public void delete(UUID id) {
        membership.require(id);
        collections.deleteById(id);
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

    /**
     * Puts the book into a manual collection, or moves it inside. Without {@code position} a new book goes to the end
     * and a member stays where it is; with one (0 is first, a position past the end means last) the book is placed
     * there. Idempotent.
     *
     * @throws ApiException {@code COLLECTION_NOT_FOUND}, {@code BOOK_NOT_FOUND} (404), {@code COLLECTION_NOT_MANUAL}
     *                      (409), {@code COLLECTION_INVALID} (400, negative position)
     */
    @Transactional
    public CollectionView add(UUID collectionId, BookId bookId, Integer position) {
        if (position != null && position < 0) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "COLLECTION_INVALID", "A position must not be negative");
        }
        BookCollection c = requireManual(collectionId);
        books.requireExists(bookId);
        lock.lockCollection(collectionId);
        List<UUID> order = order(collectionId);
        boolean member = order.remove(bookId.value());
        if (member && position == null) {
            return view(c);
        }
        int at = position == null ? order.size() : Math.min(position, order.size());
        order.add(at, bookId.value());
        if (!member) {
            jdbc.sql("INSERT INTO collection_book (collection_id, book_id, position) VALUES (:c, :b, :p)")
                    .param("c", collectionId).param("b", bookId.value()).param("p", order.size() - 1).update();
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
        BookCollection c = requireManual(collectionId);
        lock.lockCollection(collectionId);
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
