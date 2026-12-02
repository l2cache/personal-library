package com.personallibrary.discovery.internal;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.personallibrary.discovery.DiscoveryRun.DiscoveryBook;
import com.personallibrary.discovery.DiscoveryRun.DiscoveryCoverage;
import com.personallibrary.discovery.DiscoveryRun.DiscoveryNote;
import com.personallibrary.discovery.DiscoveryRun.UnusableBook;
import com.personallibrary.knowledge.KnowledgeGraph;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * Which books of the library a discovery query may use: those ready for discovery on their current text
 * ({@link KnowledgeGraph#readyBooks()}), with how completely each was read, and the reason for every other book.
 */
@Component
class DiscoveryLibrary {

    private final JdbcClient jdbc;
    private final KnowledgeGraph knowledge;

    DiscoveryLibrary(JdbcClient jdbc, KnowledgeGraph knowledge) {
        this.jdbc = jdbc;
        this.knowledge = knowledge;
    }

    /** The books at one moment: the ready ones in the order they became ready, and the coverage. */
    record Snapshot(List<DiscoveryBook> ready, Map<UUID, DiscoveryBook> byId, DiscoveryCoverage coverage,
            String version) {

        List<UUID> readyIds() {
            return ready.stream().map(DiscoveryBook::id).toList();
        }

        /** The notes every result carries about the books it could not use or used only in part. */
        List<DiscoveryNote> notes() {
            List<DiscoveryNote> notes = new ArrayList<>();
            if (coverage.readyBooks() == 0) {
                notes.add(new DiscoveryNote("NO_READY_BOOKS", coverage.libraryBooks() == 0
                        ? "The library has no books yet, so there is nothing to discover in."
                        : "None of the " + coverage.libraryBooks() + " books is ready for discovery: a book becomes ready"
                                + " when its concepts, references and overlaps have been worked out, which follows its"
                                + " indexing for questions."));
            } else if (coverage.notReadyCount() > 0) {
                notes.add(new DiscoveryNote("BOOKS_NOT_READY", coverage.notReadyCount() + " of " + coverage.libraryBooks()
                        + " books are not ready for discovery and are not used: " + names(coverage.notReady(),
                        coverage.notReadyCount()) + "."));
            }
            if (coverage.partialBooks() > 0) {
                List<String> partial = ready.stream().filter(DiscoveryBook::partial).map(DiscoveryBook::title).toList();
                notes.add(new DiscoveryNote("BOOKS_PARTLY_READ", coverage.partialBooks() + " of the books used were read"
                        + " only in part for the knowledge graph (" + String.join("; ", partial.stream().limit(5).toList())
                        + (partial.size() > 5 ? "; ..." : "") + "), so what it holds about them may be incomplete."));
            }
            return notes;
        }

        private static String names(List<UnusableBook> books, int total) {
            return String.join("; ", books.stream().limit(5).map(UnusableBook::title).toList())
                    + (total > 5 ? "; ..." : "");
        }
    }

    /** Five queries however large the library is: the ready books, their cards, the counts and the first not-ready cards. */
    Snapshot snapshot() {
        List<KnowledgeGraph.ReadyBook> readyBooks = knowledge.readyBooks();
        UUID[] readyIds = readyBooks.stream().map(KnowledgeGraph.ReadyBook::bookId).toArray(UUID[]::new);
        Map<UUID, Card> cards = new LinkedHashMap<>();
        jdbc.sql("SELECT book_id, title, authors, status, reading_status FROM book_card WHERE book_id = ANY (:ids)")
                .param("ids", readyIds).query((rs, n) -> {
                    UUID id = rs.getObject(1, UUID.class);
                    cards.put(id, new Card(id, rs.getString(2), List.of((String[]) rs.getArray(3).getArray()),
                            rs.getString(4), rs.getString(5)));
                    return null;
                }).list();
        List<DiscoveryBook> ready = new ArrayList<>();
        Map<UUID, DiscoveryBook> byId = new LinkedHashMap<>();
        // the version of the set of books: which books, and when each became ready on which text
        java.util.TreeMap<UUID, String> stamps = new java.util.TreeMap<>();
        for (KnowledgeGraph.ReadyBook readyBook : readyBooks) {
            Card card = cards.get(readyBook.bookId());
            if (card == null) {
                continue;
            }
            KnowledgeGraph.DiscoveryReadiness r = readyBook.readiness();
            DiscoveryBook book = new DiscoveryBook(card.id(), card.title(), card.authors(), r.partial(), r.gaps(),
                    r.skipped(), r.parts(), card.readingStatus());
            ready.add(book);
            byId.put(card.id(), book);
            stamps.put(card.id(), r.readyAt() + "@" + r.textGeneration());
        }
        UUID[] usable = byId.keySet().toArray(UUID[]::new);
        int libraryBooks = jdbc.sql("SELECT count(*) FROM book_card").query(Integer.class).single();
        int notReadyCount = libraryBooks - usable.length;
        List<UnusableBook> notReady = jdbc.sql("SELECT book_id, title, authors, status FROM book_card WHERE NOT (book_id ="
                + " ANY (:ids)) ORDER BY created_at, book_id LIMIT " + DiscoveryCoverage.LISTED).param("ids", usable)
                .query((rs, n) -> new UnusableBook(rs.getObject(1, UUID.class), rs.getString(2),
                        List.of((String[]) rs.getArray(3).getArray()), notReadyReason(rs.getString(4)))).list();
        return new Snapshot(ready, byId, new DiscoveryCoverage(libraryBooks, ready.size(),
                (int) ready.stream().filter(DiscoveryBook::partial).count(), notReadyCount, notReady), version(stamps));
    }

    private static String version(Map<UUID, String> stamps) {
        try {
            java.security.MessageDigest digest = java.security.MessageDigest.getInstance("MD5");
            stamps.forEach((id, stamp) -> digest.update((id + "@" + stamp + ",").getBytes(java.nio.charset.StandardCharsets.UTF_8)));
            return java.util.HexFormat.of().formatHex(digest.digest());
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** The given books of the catalog that are not ready, with the reason (the books are named by their cards). */
    List<UnusableBook> unusable(java.util.Collection<UUID> ids) {
        if (ids.isEmpty()) {
            return List.of();
        }
        return jdbc.sql("SELECT book_id, title, authors, status FROM book_card WHERE book_id = ANY (:ids) ORDER BY title,"
                + " book_id").param("ids", ids.toArray(UUID[]::new)).query((rs, n) -> new UnusableBook(
                        rs.getObject(1, UUID.class), rs.getString(2), List.of((String[]) rs.getArray(3).getArray()),
                        notReadyReason(rs.getString(4)))).list();
    }

    static String notReadyReason(String status) {
        return status.equals("READY") ? "Its concepts, references and overlaps have not been worked out yet"
                : "Still being indexed (" + status + ")";
    }

    private record Card(UUID id, String title, List<String> authors, String status, String readingStatus) {
    }
}
