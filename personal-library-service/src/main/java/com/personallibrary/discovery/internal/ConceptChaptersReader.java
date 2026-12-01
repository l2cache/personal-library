package com.personallibrary.discovery.internal;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import com.personallibrary.discovery.DiscoveryRun.ChapterMention;
import com.personallibrary.discovery.DiscoveryRun.ChaptersOfBook;
import com.personallibrary.discovery.DiscoveryRun.ConceptChapters;
import com.personallibrary.discovery.DiscoveryRun.DiscoveryBook;
import com.personallibrary.discovery.DiscoveryRun.DiscoveryCoverage;
import com.personallibrary.discovery.DiscoveryRun.DiscoveryNote;
import com.personallibrary.knowledge.KnowledgeGraph;
import com.personallibrary.processing.BookIndex;
import com.personallibrary.shared.BookId;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * The sections of the ready books that speak of one concept, book by book in reading order, each with what the author says
 * there and a link that opens the reader at that place. Books that speak of the concept but are not ready are listed apart
 * with the reason; a book that was read only in part says so.
 */
@Component
class ConceptChaptersReader {

    /** Sections listed per book. */
    static final int MAX_SECTIONS = 50;
    /** Mentions read of one book, in reading order; the count of all of them is still reported. */
    static final int MENTIONS_PER_BOOK = 500;

    private final JdbcClient jdbc;
    private final KnowledgeGraph knowledge;
    private final DiscoveryLibrary library;
    private final BookIndex index;

    ConceptChaptersReader(JdbcClient jdbc, KnowledgeGraph knowledge, DiscoveryLibrary library, BookIndex index) {
        this.jdbc = jdbc;
        this.knowledge = knowledge;
        this.library = library;
        this.index = index;
    }

    private record Mention(UUID book, UUID section, String kind, String statement, int page, long generation, long start,
            long end, String sectionTitle, String headingPath, int total) {
    }

    /**
     * @throws com.personallibrary.shared.ApiException {@code CONCEPT_NOT_FOUND} (404)
     */
    ConceptChapters read(UUID conceptId) {
        KnowledgeGraph.ConceptDetail concept = knowledge.concept(conceptId);
        DiscoveryLibrary.Snapshot snapshot = library.snapshot();
        UUID[] readyIds = snapshot.readyIds().toArray(UUID[]::new);
        // Only the ready books are read, and of each at most MENTIONS_PER_BOOK mentions in reading order (the count of
        // all of its mentions comes with each row).
        List<Mention> mentions = jdbc.sql("""
                SELECT book_id, section_id, kind, statement, pdf_page, text_generation, char_start, char_end, title,
                       heading_path, total
                FROM (SELECT m.book_id, m.section_id, m.kind, m.statement, m.pdf_page, m.text_generation, m.char_start,
                             m.char_end, s.title, k.heading_path, m.id,
                             row_number() OVER (PARTITION BY m.book_id ORDER BY m.char_start, m.id) AS n,
                             count(*) OVER (PARTITION BY m.book_id) AS total
                      FROM concept_mention m LEFT JOIN section s ON s.id = m.section_id
                          LEFT JOIN chunk k ON k.id = m.chunk_id
                      WHERE m.concept_id = :c AND m.book_id = ANY (:ready)) x
                WHERE n <= :cap ORDER BY book_id, char_start, id""").param("c", conceptId).param("ready", readyIds)
                .param("cap", MENTIONS_PER_BOOK)
                .query((rs, n) -> new Mention(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getString(3),
                        rs.getString(4), rs.getInt(5), rs.getLong(6), rs.getLong(7), rs.getLong(8), rs.getString(9),
                        rs.getString(10), rs.getInt(11))).list();
        List<UUID> notReadyBooks = jdbc.sql("SELECT DISTINCT book_id FROM concept_mention WHERE concept_id = :c AND NOT"
                + " (book_id = ANY (:ready)) ORDER BY book_id").param("c", conceptId).param("ready", readyIds)
                .query(UUID.class).list();
        Map<UUID, List<Mention>> perBook = new LinkedHashMap<>();
        mentions.forEach(m -> perBook.computeIfAbsent(m.book(), k -> new ArrayList<>()).add(m));

        List<ChaptersOfBook> books = new ArrayList<>();
        Set<UUID> notReady = new LinkedHashSet<>(notReadyBooks);
        List<DiscoveryNote> notes = new ArrayList<>();
        for (Map.Entry<UUID, List<Mention>> entry : perBook.entrySet()) {
            DiscoveryBook book = snapshot.byId().get(entry.getKey());
            if (book == null) {
                continue;
            }
            long generation = index.chunkGeneration(new BookId(book.id())).orElse(-1L);
            List<ChapterMention> chapters = chapters(entry.getValue(), generation);
            if (chapters.size() > MAX_SECTIONS) {
                notes.add(new DiscoveryNote("SECTIONS_LIMITED", "\"" + book.title() + "\" speaks of the concept in "
                        + chapters.size() + (entry.getValue().size() < entry.getValue().get(0).total() ? " or more" : "")
                        + " sections; the first " + MAX_SECTIONS + " are shown."));
            }
            books.add(new ChaptersOfBook(book, entry.getValue().get(0).total(), chapters.stream().limit(MAX_SECTIONS).toList()));
            if (book.partial()) {
                notes.add(new DiscoveryNote("BOOK_PARTLY_READ", "\"" + book.title() + "\" was read only in part ("
                        + book.gaps() + " parts unreadable, " + book.skipped() + " left unread of " + book.parts()
                        + "): it may speak of the concept in more places than shown."));
            }
        }
        books.sort(Comparator.comparingInt(ChaptersOfBook::mentions).reversed()
                .thenComparing(b -> b.book().title()));
        if (books.isEmpty()) {
            notes.add(0, new DiscoveryNote("NO_READY_BOOK_SPEAKS_OF_IT", notReady.isEmpty()
                    ? "No book speaks of this concept any more."
                    : "Only books that are not ready for discovery speak of this concept."));
        } else if (books.size() == 1) {
            notes.add(0, new DiscoveryNote("ONE_BOOK_ONLY", "Only \"" + books.get(0).book().title() + "\" speaks of this"
                    + " concept among the " + snapshot.ready().size() + " books ready for discovery, so there is nothing to"
                    + " trace across books yet; the sections below are where it speaks of it."));
        }
        if (!notReady.isEmpty()) {
            notes.add(new DiscoveryNote("BOOKS_NOT_READY", notReady.size() + " books that speak of it are not ready for"
                    + " discovery and are not used."));
        }
        return new ConceptChapters(conceptId, concept.name(), concept.description(), concept.aliases(), books,
                library.unusable(notReady.stream().limit(DiscoveryCoverage.LISTED).toList()), notes);
    }

    /** Mentions grouped by section, in reading order. */
    private static List<ChapterMention> chapters(List<Mention> mentions, long generation) {
        Map<String, List<Mention>> bySection = new LinkedHashMap<>();
        for (Mention m : mentions) {
            String key = m.section() != null ? m.section().toString() : "page " + m.page();
            bySection.computeIfAbsent(key, k -> new ArrayList<>()).add(m);
        }
        List<ChapterMention> chapters = new ArrayList<>();
        for (List<Mention> own : bySection.values()) {
            Mention best = own.stream().min(Comparator.comparingInt((Mention m) -> Places.kindRank(m.kind()))
                    .thenComparingLong(Mention::start)).orElseThrow();
            String title = best.sectionTitle() != null ? best.sectionTitle() : "Page " + best.page();
            List<String> kinds = own.stream().map(Mention::kind).distinct()
                    .sorted(Comparator.comparingInt(Places::kindRank)).toList();
            boolean current = best.generation() == generation;
            chapters.add(new ChapterMention(best.section(), title, best.headingPath() != null ? best.headingPath() : title,
                    own.stream().mapToInt(Mention::page).min().orElse(best.page()), own.size(), kinds, best.statement(),
                    KnowledgeGraph.readerPath(best.book(), best.page(), current ? best.start() : null,
                            current ? best.end() : null, generation)));
        }
        return chapters;
    }
}
