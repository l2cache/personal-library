package com.personallibrary.discovery.internal;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import com.personallibrary.catalog.BookService;
import com.personallibrary.discovery.DiscoveryRun.DiscoveryNote;
import com.personallibrary.discovery.DiscoveryRun.RelatedBook;
import com.personallibrary.discovery.DiscoveryRun.RelatedBooks;
import com.personallibrary.discovery.DiscoveryRun.RelatedReason;
import com.personallibrary.knowledge.KnowledgeGraph;
import com.personallibrary.shared.ApiException;
import com.personallibrary.shared.BookId;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * Books related to a book, each with the reasons: overlapping text, concepts spoken of in both, a reference either way, the
 * same author, the same category. The first three come from the knowledge graph and exist only when both books are ready
 * for discovery; a book that is not ready is related to others by author and category alone, and the result says so.
 */
@Component
class RelatedBooksFinder {

    static final int DEFAULT_LIMIT = 20;
    static final int MAX_LIMIT = 50;
    /** Concept names a reason lists. */
    static final int NAMED_CONCEPTS = 3;
    static final double OVERLAP_WEIGHT = 2.0;
    static final double CONCEPT_WEIGHT = 1.0;
    static final int FULL_CONCEPTS = 5;
    static final double REFERENCE_WEIGHT = 1.0;
    static final double AUTHOR_WEIGHT = 0.6;
    static final double CATEGORY_WEIGHT = 0.4;

    private final BookService books;
    private final KnowledgeGraph knowledge;
    private final JdbcClient jdbc;

    RelatedBooksFinder(BookService books, KnowledgeGraph knowledge, JdbcClient jdbc) {
        this.books = books;
        this.knowledge = knowledge;
        this.jdbc = jdbc;
    }

    private static final class Related {
        final List<RelatedReason> reasons = new ArrayList<>();
        double score;

        void add(String kind, String text, double weight) {
            reasons.add(new RelatedReason(kind, text));
            score += weight;
        }
    }

    RelatedBooks find(UUID id, Integer limit) {
        books.requireExists(new BookId(id));
        int max = limit == null ? DEFAULT_LIMIT : limit;
        if (max < 1 || max > MAX_LIMIT) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "DISCOVERY_INPUT_INVALID", "The limit is between 1 and " + MAX_LIMIT);
        }
        boolean ready = knowledge.readiness(new BookId(id)).ready();
        Set<UUID> readyBooks = new LinkedHashSet<>(knowledge.discoveryReadyBooks());
        Map<UUID, Related> related = new LinkedHashMap<>();
        List<DiscoveryNote> notes = new ArrayList<>();

        // the same author and the same category: the catalog
        jdbc.sql("""
                SELECT o.book_id, (SELECT string_agg(a.display_name, ', ' ORDER BY a.display_name) FROM author a
                                   WHERE a.id = ANY (o.author_ids) AND a.id = ANY (me.author_ids))
                FROM book_card me JOIN book_card o ON o.book_id <> me.book_id AND o.author_ids && me.author_ids
                WHERE me.book_id = :id""").param("id", id).query((rs, n) -> {
                    related.computeIfAbsent(rs.getObject(1, UUID.class), k -> new Related()).add("SAME_AUTHOR",
                            "Also by " + rs.getString(2), AUTHOR_WEIGHT);
                    return null;
                }).list();
        jdbc.sql("""
                SELECT o.book_id, (SELECT string_agg(c.name, ', ' ORDER BY c.name) FROM category c
                                   WHERE c.id = ANY (o.category_ids) AND c.id = ANY (me.category_ids))
                FROM book_card me JOIN book_card o ON o.book_id <> me.book_id AND o.category_ids && me.category_ids
                WHERE me.book_id = :id""").param("id", id).query((rs, n) -> {
                    related.computeIfAbsent(rs.getObject(1, UUID.class), k -> new Related()).add("SAME_CATEGORY",
                            "In the same category: " + rs.getString(2), CATEGORY_WEIGHT);
                    return null;
                }).list();

        if (ready) {
            graph(id, readyBooks, related);
        } else {
            notes.add(new DiscoveryNote("BOOK_NOT_READY", "This book is not ready for discovery yet (its concepts, references and"
                    + " overlaps have not been worked out), so only the books that share its author or category are shown."));
        }
        Map<UUID, Card> cards = cards(related.keySet());
        List<RelatedBook> list = related.entrySet().stream().filter(e -> cards.containsKey(e.getKey()))
                .map(e -> new RelatedBook(e.getKey(), cards.get(e.getKey()).title(), cards.get(e.getKey()).authors(),
                        readyBooks.contains(e.getKey()), Math.round(e.getValue().score * 1000.0) / 1000.0,
                        e.getValue().reasons))
                .sorted(Comparator.comparingDouble(RelatedBook::score).reversed().thenComparing(RelatedBook::title)
                        .thenComparing(RelatedBook::id)).toList();
        if (list.size() > max) {
            notes.add(new DiscoveryNote("RELATED_LIMITED", list.size() + " books are related; the " + max + " most related are"
                    + " shown."));
            list = list.subList(0, max);
        }
        if (list.isEmpty()) {
            notes.add(new DiscoveryNote("NOTHING_RELATED", ready
                    ? "No other book shares an author or a category with this book, overlaps it, refers to it or is referred"
                            + " to by it, or speaks of a concept it speaks of."
                    : "No other book shares an author or a category with this book."));
        }
        return new RelatedBooks(id, ready, list, notes);
    }

    /** Overlap, concepts and references with the other ready books. */
    private void graph(UUID id, Set<UUID> readyBooks, Map<UUID, Related> related) {
        UUID[] ready = readyBooks.toArray(UUID[]::new);
        jdbc.sql("""
                SELECT CASE WHEN book_a = :id THEN book_b ELSE book_a END, score,
                       CASE WHEN book_a = :id THEN shared_ratio_a ELSE shared_ratio_b END,
                       CASE WHEN book_a = :id THEN shared_ratio_b ELSE shared_ratio_a END
                FROM book_overlap WHERE (book_a = :id AND book_b = ANY (:ready)) OR (book_b = :id AND book_a = ANY (:ready))""")
                .param("id", id).param("ready", ready).query((rs, n) -> {
                    related.computeIfAbsent(rs.getObject(1, UUID.class), k -> new Related()).add("OVERLAP",
                            percent(rs.getDouble(3)) + " of this book and " + percent(rs.getDouble(4)) + " of the other"
                                    + " overlap", OVERLAP_WEIGHT * rs.getDouble(2));
                    return null;
                }).list();
        jdbc.sql("""
                SELECT o.book_id, count(DISTINCT o.concept_id), (array_agg(DISTINCT c.name))
                FROM concept_mention o JOIN concept c ON c.id = o.concept_id
                WHERE o.book_id = ANY (:ready) AND o.book_id <> :id
                  AND o.concept_id IN (SELECT m.concept_id FROM concept_mention m WHERE m.book_id = :id)
                GROUP BY o.book_id""").param("id", id).param("ready", ready).query((rs, n) -> {
                    int count = rs.getInt(2);
                    List<String> names = new ArrayList<>(List.of((String[]) rs.getArray(3).getArray()));
                    java.util.Collections.sort(names);
                    related.computeIfAbsent(rs.getObject(1, UUID.class), k -> new Related()).add("SHARED_CONCEPTS",
                            "Speaks of " + count + (count == 1 ? " concept" : " concepts") + " this book speaks of: "
                                    + String.join(", ", names.subList(0, Math.min(NAMED_CONCEPTS, names.size())))
                                    + (count > NAMED_CONCEPTS ? ", ..." : ""),
                            CONCEPT_WEIGHT * Math.min(count, FULL_CONCEPTS) / FULL_CONCEPTS);
                    return null;
                }).list();
        jdbc.sql("SELECT DISTINCT resolved_book_id FROM work_reference WHERE citing_book_id = :id AND resolved_book_id = ANY"
                + " (:ready)").param("id", id).param("ready", ready).query((rs, n) -> {
                    related.computeIfAbsent(rs.getObject(1, UUID.class), k -> new Related()).add("REFERS_TO",
                            "This book refers to it", REFERENCE_WEIGHT);
                    return null;
                }).list();
        jdbc.sql("SELECT DISTINCT citing_book_id FROM work_reference WHERE resolved_book_id = :id AND citing_book_id <> :id"
                + " AND citing_book_id = ANY (:ready)").param("id", id).param("ready", ready).query((rs, n) -> {
                    related.computeIfAbsent(rs.getObject(1, UUID.class), k -> new Related()).add("REFERRED_BY",
                            "It refers to this book", REFERENCE_WEIGHT);
                    return null;
                }).list();
    }

    private record Card(String title, List<String> authors) {
    }

    private Map<UUID, Card> cards(Set<UUID> ids) {
        Map<UUID, Card> cards = new LinkedHashMap<>();
        if (ids.isEmpty()) {
            return cards;
        }
        jdbc.sql("SELECT book_id, title, authors FROM book_card WHERE book_id = ANY (:ids)")
                .param("ids", ids.toArray(UUID[]::new)).query((rs, n) -> {
                    cards.put(rs.getObject(1, UUID.class), new Card(rs.getString(2),
                            List.of((String[]) rs.getArray(3).getArray())));
                    return null;
                }).list();
        return cards;
    }

    private static String percent(double share) {
        return Math.round(share * 100) + "%";
    }
}
