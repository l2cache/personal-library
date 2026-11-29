package com.personallibrary.catalog;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

/**
 * Who wrote a book, as far as "the same author" matters when books are set side by side: the <em>author unit</em> of a
 * book is the set of the catalog authors recorded for it ({@code book_author}), each identified by the normalised name
 * that {@link Author#normalize} computes when authors are written and the {@code author.normalized_name} column keeps
 * unique. Two books are of one unit when they have exactly the same authors, in any order; so a book by Alice and Bob is
 * a unit of its own, neither Alice's nor Bob's. A book without any recorded author is a unit of its own too, because
 * nothing says whose voice it is.
 *
 * <p>The unit follows the catalog, not the text on the cover: name variants ("V. Subramaniam", "Venkat Subramaniam") are
 * different authors until the owner corrects the name, and two people with one name are one author. Roles
 * ({@code book_author.role}) are not told apart: the editors of an edited volume count as its authors.
 */
@Service
public class AuthorUnits {

    /**
     * @param key         identity of the unit: the sorted ids of its authors, or {@code book:<id>} for a book without
     *                    authors
     * @param authorNames display names of the authors in the order of the first book that has them; empty for a book
     *                    without authors
     * @param bookIds     the books of the unit among those asked about, in the order asked
     */
    public record Unit(String key, List<String> authorNames, List<UUID> bookIds) {
        public Unit {
            authorNames = List.copyOf(authorNames);
            bookIds = List.copyOf(bookIds);
        }
    }

    private final JdbcClient jdbc;

    AuthorUnits(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * The units of the given books, in the order in which their first book appears in {@code bookIds}. One statement,
     * whatever the number of books. An id that is no book is a unit of its own without names.
     */
    public List<Unit> unitsOf(Collection<UUID> bookIds) {
        List<UUID> ids = List.copyOf(new java.util.LinkedHashSet<>(bookIds));
        if (ids.isEmpty()) {
            return List.of();
        }
        Map<UUID, List<UUID>> authorIds = new LinkedHashMap<>();
        Map<UUID, List<String>> names = new LinkedHashMap<>();
        jdbc.sql("""
                SELECT ba.book_id, a.id, a.display_name FROM book_author ba JOIN author a ON a.id = ba.author_id
                WHERE ba.book_id = ANY (SELECT unnest(CAST(:ids AS uuid[]))) ORDER BY ba.book_id, ba.ordinal""")
                .param("ids", SqlArrays.uuids(ids)).query((rs, n) -> {
                    UUID book = rs.getObject(1, UUID.class);
                    authorIds.computeIfAbsent(book, k -> new ArrayList<>()).add(rs.getObject(2, UUID.class));
                    names.computeIfAbsent(book, k -> new ArrayList<>()).add(rs.getString(3));
                    return 0;
                }).list();
        Map<String, List<UUID>> booksOf = new LinkedHashMap<>();
        Map<String, List<String>> namesOf = new LinkedHashMap<>();
        for (UUID book : ids) {
            String key = key(book, authorIds.get(book));
            booksOf.computeIfAbsent(key, k -> new ArrayList<>()).add(book);
            namesOf.putIfAbsent(key, names.getOrDefault(book, List.of()));
        }
        List<Unit> units = new ArrayList<>();
        booksOf.forEach((key, books) -> units.add(new Unit(key, namesOf.get(key), books)));
        return units;
    }

    /**
     * How many different units the given books have, counted in the database and stopping at {@code atMost} (a caller
     * that needs "at least two" asks for 2, however large the scope is).
     */
    public int countUnits(Collection<UUID> bookIds, int atMost) {
        if (bookIds.isEmpty() || atMost < 1) {
            return 0;
        }
        return jdbc.sql("""
                SELECT count(*) FROM (
                    SELECT DISTINCT coalesce((SELECT string_agg(ba.author_id::text, '+' ORDER BY ba.author_id)
                                              FROM book_author ba WHERE ba.book_id = b.id), 'book:' || b.id) AS unit
                    FROM unnest(CAST(:ids AS uuid[])) AS b(id) LIMIT :atMost) u""")
                .param("ids", SqlArrays.uuids(bookIds)).param("atMost", atMost).query(Integer.class).single();
    }

    private static String key(UUID book, List<UUID> authors) {
        if (authors == null || authors.isEmpty()) {
            return "book:" + book;
        }
        return authors.stream().map(UUID::toString).sorted().distinct().collect(java.util.stream.Collectors.joining("+"));
    }
}
