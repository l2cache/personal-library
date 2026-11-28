package com.personallibrary.organization;

import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;

import com.personallibrary.catalog.CatalogSearch;
import com.personallibrary.catalog.CatalogSearch.BookCardPage;
import com.personallibrary.catalog.CatalogSearch.Dangling;
import com.personallibrary.catalog.CatalogSort;
import com.personallibrary.organization.internal.CollectionRepository;
import com.personallibrary.shared.ApiException;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

/**
 * Which books are in a collection: the one question every consumer asks, whatever the kind of the collection, and the
 * one place that decides it.
 *
 * <ul>
 *   <li>A {@link CollectionKind#MANUAL} collection holds its stored list, in the owner's order.</li>
 *   <li>A {@link CollectionKind#SMART} collection holds what its criteria match <em>now</em>, evaluated by
 *       {@link CatalogSearch} exactly as the library grid evaluates a search.</li>
 *   <li><strong>Unlike an ad-hoc search</strong> (which ignores a deleted tag, author or category and reports it), a
 *       saved smart collection with any such reference is {@link CollectionState#NEEDS_ATTENTION}, and one whose
 *       stored criteria cannot be read is {@link CollectionState#UNREADABLE}: both hold <em>no</em> books (count 0, no
 *       page, empty ids, a predicate that is false) until the owner repairs the criteria. Reason: ignoring the
 *       reference would widen the collection to books the owner never chose, and a conversation scoped to it would
 *       answer from them.</li>
 *   <li>Only catalog-ready books are members.</li>
 * </ul>
 *
 * <p>This is the public port other modules use (for example to scope a search to a collection); they never read
 * {@code collection_book} or the criteria themselves. Use {@link #predicate} to filter in SQL; {@link #bookIds} is a
 * snapshot helper that loads every id and is meant for small results (a collection is at most the library).
 */
@Service
public class CollectionMembership {

    /** The state of a collection and, for {@link CollectionState#NEEDS_ATTENTION}, the references that are gone. */
    public record Status(CollectionState state, Dangling dangling) {

        static final Status OK = new Status(CollectionState.OK, Dangling.NONE);
        static final Status UNREADABLE = new Status(CollectionState.UNREADABLE, Dangling.NONE);

        public boolean holdsBooks() {
            return state == CollectionState.OK;
        }
    }

    /**
     * A condition on a book id column, to embed in a statement; every parameter name starts with the prefix given to
     * {@link #predicate}.
     */
    public record Predicate(String sql, Map<String, Object> params) {
    }

    private final CollectionRepository collections;
    private final CatalogSearch search;
    private final JdbcClient jdbc;

    CollectionMembership(CollectionRepository collections, CatalogSearch search, JdbcClient jdbc) {
        this.collections = collections;
        this.search = search;
        this.jdbc = jdbc;
    }

    /** @throws ApiException {@code COLLECTION_NOT_FOUND} (404) */
    BookCollection require(UUID collectionId) {
        return collections.findById(collectionId).orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND,
                "COLLECTION_NOT_FOUND", "There is no collection " + collectionId));
    }

    /** @throws ApiException {@code COLLECTION_NOT_FOUND} (404) */
    public Status status(UUID collectionId) {
        return status(require(collectionId));
    }

    Status status(BookCollection collection) {
        return statuses(List.of(collection)).get(collection.id());
    }

    /** The states of many collections with one reference check per kind of reference, not one per collection. */
    Map<UUID, Status> statuses(List<BookCollection> list) {
        Set<UUID> authors = new TreeSet<>();
        Set<UUID> tags = new TreeSet<>();
        Set<UUID> categories = new TreeSet<>();
        for (BookCollection c : list) {
            if (c.kind() == CollectionKind.SMART && c.criteria() != null) {
                authors.addAll(c.criteria().authorIds());
                tags.addAll(c.criteria().tagIds());
                categories.addAll(c.criteria().categoryIds());
            }
        }
        CatalogSearch.References existing = authors.isEmpty() && tags.isEmpty() && categories.isEmpty() ? null
                : search.existing(authors, tags, categories);
        Map<UUID, Status> result = new HashMap<>();
        for (BookCollection c : list) {
            if (c.kind() == CollectionKind.MANUAL) {
                result.put(c.id(), Status.OK);
            } else if (c.criteria() == null) {
                result.put(c.id(), Status.UNREADABLE);
            } else {
                Dangling dangling = existing == null ? Dangling.NONE : CatalogSearch.danglingOf(c.criteria(), existing);
                result.put(c.id(), dangling.isEmpty() ? Status.OK
                        : new Status(CollectionState.NEEDS_ATTENTION, dangling));
            }
        }
        return result;
    }

    /** The references of a smart collection's criteria that no longer exist; empty for any other collection. */
    public Dangling dangling(UUID collectionId) {
        return status(collectionId).dangling();
    }

    /**
     * Every member, as ids: a manual collection in its order, a smart one newest first; empty unless the collection
     * is {@link CollectionState#OK}. A snapshot: it grows with the library, so prefer {@link #predicate} for
     * filtering.
     *
     * @throws ApiException {@code COLLECTION_NOT_FOUND} (404)
     */
    public List<UUID> bookIds(UUID collectionId) {
        BookCollection collection = require(collectionId);
        if (!status(collection).holdsBooks()) {
            return List.of();
        }
        if (collection.kind() == CollectionKind.SMART) {
            return search.bookIdsOf(collection.criteria());
        }
        return jdbc.sql("""
                SELECT cb.book_id FROM collection_book cb JOIN book_card c ON c.book_id = cb.book_id
                WHERE cb.collection_id = :id ORDER BY cb.position""").param("id", collectionId).query(UUID.class)
                .list();
    }

    /** How many books the collection holds now (0 unless it is {@link CollectionState#OK}). */
    public long count(UUID collectionId) {
        BookCollection collection = require(collectionId);
        return counts(List.of(collection), Map.of(collection.id(), status(collection))).get(collection.id());
    }

    /** Book counts of many collections: manual ones in one grouped statement, each smart one in one count. */
    Map<UUID, Long> counts(List<BookCollection> list, Map<UUID, Status> statuses) {
        Map<UUID, Long> counts = new HashMap<>();
        Set<UUID> manual = new HashSet<>();
        List<BookCollection> smart = new ArrayList<>();
        for (BookCollection c : list) {
            counts.put(c.id(), 0L);
            if (c.kind() == CollectionKind.MANUAL) {
                manual.add(c.id());
            } else if (statuses.get(c.id()).holdsBooks()) {
                smart.add(c);
            }
        }
        for (BookCollection c : smart) {
            counts.put(c.id(), search.countOf(c.criteria()));
        }
        if (!manual.isEmpty()) {
            jdbc.sql("""
                    SELECT cb.collection_id, count(*) FROM collection_book cb
                    JOIN book_card c ON c.book_id = cb.book_id GROUP BY cb.collection_id""").query((rs, row) -> {
                        UUID id = rs.getObject(1, UUID.class);
                        if (manual.contains(id)) {
                            counts.put(id, rs.getLong(2));
                        }
                        return null;
                    }).list();
        }
        return counts;
    }

    /**
     * The collection as a condition on a book id column: {@code <column> IN (SELECT ...)} for a collection that holds
     * books, {@code FALSE} for one that is {@link CollectionState#NEEDS_ATTENTION} or
     * {@link CollectionState#UNREADABLE}. It selects exactly the ids {@link #bookIds} returns. Embed it with its
     * parameters in any statement, so a search can be restricted to a collection without materialising its ids.
     *
     * @param bookIdColumn a column expression such as {@code ch.book_id}
     * @param paramPrefix  a prefix for every bound parameter name, unique within the statement (such as
     *                     {@code scope_})
     * @throws ApiException {@code COLLECTION_NOT_FOUND} (404)
     */
    public Predicate predicate(UUID collectionId, String bookIdColumn, String paramPrefix) {
        BookCollection collection = require(collectionId);
        if (!status(collection).holdsBooks()) {
            return new Predicate("FALSE", Map.of());
        }
        if (collection.kind() == CollectionKind.SMART) {
            CatalogSearch.IdSelect select = search.bookIdSelect(collection.criteria(), paramPrefix);
            return new Predicate(bookIdColumn + " IN (" + select.sql() + ")", select.params());
        }
        String param = paramPrefix + "collection";
        return new Predicate(bookIdColumn + " IN (SELECT cb.book_id FROM collection_book cb JOIN book_card c"
                + " ON c.book_id = cb.book_id WHERE cb.collection_id = :" + param + ")", Map.of(param, collectionId));
    }

    /**
     * One page of the collection's cards; empty unless the collection is {@link CollectionState#OK} (the dangling
     * references of a collection that needs attention are reported in the page). A manual collection is in the
     * owner's order and ignores {@code sort}; a smart one is sorted like a catalog search (null for the default) and
     * its cursor is bound to its criteria, so a cursor from before the criteria changed is {@code CURSOR_MISMATCH}.
     *
     * @throws ApiException {@code COLLECTION_NOT_FOUND} (404), {@code LIMIT_INVALID}, {@code CURSOR_INVALID},
     *                      {@code CURSOR_MISMATCH} (400)
     */
    public BookCardPage page(UUID collectionId, CatalogSort sort, String cursor, int limit) {
        BookCollection collection = require(collectionId);
        Status status = status(collection);
        if (limit < 1 || limit > CatalogSearch.MAX_PAGE_SIZE) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "LIMIT_INVALID",
                    "The limit must be between 1 and " + CatalogSearch.MAX_PAGE_SIZE);
        }
        if (!status.holdsBooks()) {
            return new BookCardPage(List.of(), null, status.dangling());
        }
        if (collection.kind() == CollectionKind.SMART) {
            return search.search(collection.criteria(), sort, cursor, limit);
        }
        int after = cursor == null ? -1 : decode(cursor, collectionId);
        List<Integer> positions = new ArrayList<>();
        List<UUID> ids = new ArrayList<>();
        jdbc.sql("""
                SELECT cb.book_id, cb.position FROM collection_book cb JOIN book_card c ON c.book_id = cb.book_id
                WHERE cb.collection_id = :id AND cb.position > :after ORDER BY cb.position LIMIT :limit""")
                .param("id", collectionId).param("after", after).param("limit", limit + 1).query((rs, row) -> {
                    ids.add(rs.getObject(1, UUID.class));
                    positions.add(rs.getInt(2));
                    return null;
                }).list();
        boolean more = ids.size() > limit;
        List<UUID> pageIds = more ? ids.subList(0, limit) : ids;
        String next = more ? encode(collectionId, positions.get(limit - 1)) : null;
        return new BookCardPage(search.cards(pageIds), next, Dangling.NONE);
    }

    private static String encode(UUID collectionId, int position) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(
                (position + "|" + URLEncoder.encode(collectionId.toString(), StandardCharsets.UTF_8))
                        .getBytes(StandardCharsets.UTF_8));
    }

    private static int decode(String cursor, UUID collectionId) {
        String[] parts;
        int position;
        try {
            parts = new String(Base64.getUrlDecoder().decode(cursor), StandardCharsets.UTF_8).split("[|]", -1);
            if (parts.length != 2) {
                throw new IllegalArgumentException("not a cursor");
            }
            position = Integer.parseInt(parts[0]);
            UUID.fromString(URLDecoder.decode(parts[1], StandardCharsets.UTF_8));
        } catch (RuntimeException e) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "CURSOR_INVALID", "The cursor is not valid");
        }
        if (!collectionId.toString().equals(URLDecoder.decode(parts[1], StandardCharsets.UTF_8))) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "CURSOR_MISMATCH",
                    "The cursor belongs to another collection; start again from the first page");
        }
        return position;
    }
}
