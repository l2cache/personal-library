package com.personallibrary.organization;

import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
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
 * Which books are in a collection: the one question every consumer asks, whatever the kind of the collection. The
 * books of a {@link CollectionKind#MANUAL} collection are its stored list, in the owner's order; those of a
 * {@link CollectionKind#SMART} collection are what its criteria match <em>now</em>, evaluated by
 * {@link CatalogSearch} exactly as the library grid evaluates them (so dangling references behave the same: they are
 * ignored and reported). Only catalog-ready books are members.
 *
 * <p>This is the public port other modules use to resolve a collection (for example to restrict a search to it); they
 * never read {@code collection_book} or the criteria themselves.
 */
@Service
public class CollectionMembership {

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

    /**
     * Every member, as ids: a manual collection in its order, a smart one newest first. A caller that needs the set
     * of books a collection stands for (a scope) uses this at the moment it needs it.
     *
     * @throws ApiException {@code COLLECTION_NOT_FOUND} (404)
     */
    public List<UUID> bookIds(UUID collectionId) {
        BookCollection collection = require(collectionId);
        if (collection.kind() == CollectionKind.SMART) {
            return search.bookIds(collection.criteria());
        }
        return jdbc.sql("""
                SELECT cb.book_id FROM collection_book cb JOIN book_card c ON c.book_id = cb.book_id
                WHERE cb.collection_id = :id ORDER BY cb.position""").param("id", collectionId).query(UUID.class)
                .list();
    }

    /** How many books the collection holds now. */
    public long count(UUID collectionId) {
        return count(require(collectionId));
    }

    long count(BookCollection collection) {
        if (collection.kind() == CollectionKind.SMART) {
            return search.count(collection.criteria());
        }
        return jdbc.sql("""
                SELECT count(*) FROM collection_book cb JOIN book_card c ON c.book_id = cb.book_id
                WHERE cb.collection_id = :id""").param("id", collection.id()).query(Long.class).single();
    }

    /** The references of a smart collection's criteria that no longer exist; always empty for a manual one. */
    public Dangling dangling(UUID collectionId) {
        return dangling(require(collectionId));
    }

    Dangling dangling(BookCollection collection) {
        return collection.kind() == CollectionKind.SMART ? search.resolve(collection.criteria()).dangling()
                : Dangling.NONE;
    }

    /**
     * One page of the collection's cards. A manual collection is in the owner's order and ignores {@code sort}; a
     * smart one is sorted like a catalog search (null for the default) and its cursor is bound to its criteria, so a
     * cursor from before the criteria changed is {@code CURSOR_MISMATCH}.
     *
     * @throws ApiException {@code COLLECTION_NOT_FOUND} (404), {@code LIMIT_INVALID}, {@code CURSOR_INVALID},
     *                      {@code CURSOR_MISMATCH} (400)
     */
    public BookCardPage page(UUID collectionId, CatalogSort sort, String cursor, int limit) {
        BookCollection collection = require(collectionId);
        if (collection.kind() == CollectionKind.SMART) {
            return search.search(collection.criteria(), sort, cursor, limit);
        }
        if (limit < 1 || limit > CatalogSearch.MAX_PAGE_SIZE) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "LIMIT_INVALID",
                    "The limit must be between 1 and " + CatalogSearch.MAX_PAGE_SIZE);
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
