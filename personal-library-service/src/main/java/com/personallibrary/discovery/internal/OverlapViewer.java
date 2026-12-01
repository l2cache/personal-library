package com.personallibrary.discovery.internal;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import com.personallibrary.catalog.BookService;
import com.personallibrary.catalog.ExcerptPolicies;
import com.personallibrary.catalog.ExcerptPolicy;
import com.personallibrary.discovery.DiscoveryRun.BookPairOverlap;
import com.personallibrary.discovery.DiscoveryRun.DiscoveryNote;
import com.personallibrary.discovery.DiscoveryRun.OverlapBook;
import com.personallibrary.discovery.DiscoveryRun.OverlapPassage;
import com.personallibrary.discovery.DiscoveryRun.OverlapSample;
import com.personallibrary.discovery.DiscoveryRun.OverlapSection;
import com.personallibrary.discovery.DiscoveryRun.OverlapTopic;
import com.personallibrary.knowledge.BookOverlaps;
import com.personallibrary.knowledge.KnowledgeGraph;
import com.personallibrary.retrieval.FoundPassage;
import com.personallibrary.retrieval.PassageRetriever;
import com.personallibrary.retrieval.ScopeResolution;
import com.personallibrary.retrieval.ScopeResolver;
import com.personallibrary.retrieval.SourceScope;
import com.personallibrary.shared.ApiException;
import com.personallibrary.shared.BookId;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * What two books share: the overlap the OVERLAP stage stored (score, shares, the section pairs with their topic) with, for
 * each section pair, the passages that brought the two sections together, one from each side, within each book's excerpt
 * policy. Reads stored data only: no model call and nothing is stored.
 */
@Component
class OverlapViewer {

    private static final Logger log = LoggerFactory.getLogger(OverlapViewer.class);
    private static final List<String> LEVELS = List.of("near-duplicate", "overlapping");

    private final BookService books;
    private final KnowledgeGraph knowledge;
    private final BookOverlaps overlaps;
    private final ScopeResolver scopes;
    private final PassageRetriever retriever;
    private final ExcerptPolicies excerpts;
    private final JdbcClient jdbc;
    private final JsonMapper json;

    OverlapViewer(BookService books, KnowledgeGraph knowledge, BookOverlaps overlaps, ScopeResolver scopes,
            PassageRetriever retriever, ExcerptPolicies excerpts, JdbcClient jdbc, JsonMapper json) {
        this.books = books;
        this.knowledge = knowledge;
        this.overlaps = overlaps;
        this.scopes = scopes;
        this.retriever = retriever;
        this.excerpts = excerpts;
        this.jdbc = jdbc;
        this.json = json;
    }

    /** A sample of a section pair: the chunks, from the side of book A and of book B. */
    private record Sample(UUID chunkA, UUID chunkB, double similarity) {
    }

    BookPairOverlap view(UUID a, UUID b) {
        if (a == null || b == null) {
            throw invalid("Both bookA and bookB are needed");
        }
        if (a.equals(b)) {
            throw invalid("A book overlaps itself entirely; give two different books");
        }
        books.requireExists(new BookId(a));
        books.requireExists(new BookId(b));
        KnowledgeGraph.DiscoveryReadiness readyA = knowledge.readiness(new BookId(a));
        KnowledgeGraph.DiscoveryReadiness readyB = knowledge.readiness(new BookId(b));
        OverlapBook bookA = card(a, readyA.ready());
        OverlapBook bookB = card(b, readyB.ready());
        List<DiscoveryNote> notes = new ArrayList<>();
        if (!readyA.ready() || !readyB.ready()) {
            List<String> pending = new ArrayList<>();
            if (!readyA.ready()) {
                pending.add("\"" + bookA.title() + "\"");
            }
            if (!readyB.ready()) {
                pending.add("\"" + bookB.title() + "\"");
            }
            notes.add(new DiscoveryNote("BOOKS_NOT_READY", String.join(" and ", pending) + (pending.size() > 1 ? " are" : " is")
                    + " not ready for discovery, so the overlap of the two has not been worked out; nothing can be said"
                    + " about it yet."));
            return new BookPairOverlap(bookA, bookB, false, null, 0, 0, List.of(), List.of(), notes);
        }
        for (var entry : List.of(Map.entry(bookA, readyA), Map.entry(bookB, readyB))) {
            if (entry.getValue().partial()) {
                notes.add(new DiscoveryNote("BOOK_PARTLY_READ", "\"" + entry.getKey().title() + "\" was read only in part ("
                        + entry.getValue().gaps() + " parts unreadable, " + entry.getValue().skipped() + " left unread of "
                        + entry.getValue().parts() + "): its overlap with the other book may be larger than shown."));
            }
        }
        BookOverlaps.BookOverlap overlap = overlaps.pair(new BookId(a), new BookId(b)).orElse(null);
        if (overlap == null) {
            notes.add(new DiscoveryNote("NO_OVERLAP", "The two books were compared and no section of one says much the same"
                    + " as a section of the other (a pair of sections needs to be judged overlapping or a near-duplicate)."));
            return new BookPairOverlap(bookA, bookB, true, 0.0, 0, 0, List.of(), List.of(), notes);
        }
        Map<String, List<Sample>> samples = samples(a, b);
        Set<UUID> chunkIds = new LinkedHashSet<>();
        samples.values().forEach(l -> l.forEach(s -> {
            chunkIds.add(s.chunkA());
            chunkIds.add(s.chunkB());
        }));
        List<FoundPassage> read = chunkIds.isEmpty() ? List.of() : readChunks(a, b, chunkIds, notes);
        Map<UUID, ExcerptPolicy> policies = excerpts.of(List.of(a, b));
        List<OverlapSection> sections = new ArrayList<>();
        boolean missing = false;
        for (BookOverlaps.SectionOverlapPair pair : overlap.sections()) {
            List<OverlapSample> shown = new ArrayList<>();
            for (Sample s : samples.getOrDefault(pair.mine().sectionId() + ":" + pair.theirs().sectionId(), List.of())) {
                FoundPassage left = passageOf(read, s.chunkA());
                FoundPassage right = passageOf(read, s.chunkB());
                if (left == null || right == null) {
                    missing = true;
                    continue;
                }
                shown.add(new OverlapSample(passage(left, policies.get(a)), passage(right, policies.get(b)),
                        round(s.similarity())));
            }
            sections.add(new OverlapSection(pair.mine(), pair.theirs(), pair.level(), pair.score(), pair.similarity(),
                    pair.topic(), pair.topicConceptId(), shown));
        }
        if (missing) {
            notes.add(new DiscoveryNote("SAMPLES_UNAVAILABLE", "Some sample passages are not shown: the text of a book was cut"
                    + " again since the overlap was computed, or the book is not ready for questions."));
        }
        return new BookPairOverlap(bookA, bookB, true, overlap.score(), overlap.sharedMine(), overlap.sharedTheirs(),
                topics(sections), sections, notes);
    }

    private static List<OverlapTopic> topics(List<OverlapSection> sections) {
        Map<String, List<OverlapSection>> byTopic = new LinkedHashMap<>();
        sections.forEach(s -> byTopic.computeIfAbsent(s.topic(), k -> new ArrayList<>()).add(s));
        List<OverlapTopic> topics = new ArrayList<>();
        byTopic.forEach((topic, list) -> {
            String best = list.stream().map(OverlapSection::level).min(java.util.Comparator.comparingInt(l -> {
                int i = LEVELS.indexOf(l);
                return i < 0 ? LEVELS.size() : i;
            })).orElse("overlapping");
            topics.add(new OverlapTopic(topic, list.get(0).topicConceptId(), list.size(), best));
        });
        return topics;
    }

    private OverlapPassage passage(FoundPassage p, ExcerptPolicy policy) {
        String text = policy == null ? null : policy.apply(p.text());
        return new OverlapPassage(text, p.place().headingPath(), p.pdfPageStart(), p.printedPageStart(),
                KnowledgeGraph.readerPath(p.book().id(), p.pdfPageStart(), p.coreStart(), p.charEnd(), p.textGeneration()));
    }

    private List<FoundPassage> readChunks(UUID a, UUID b, Set<UUID> chunkIds, List<DiscoveryNote> notes) {
        ScopeResolution resolution = scopes.resolve(new SourceScope.SelectedBooks(List.of(a, b)));
        if (!resolution.usable()) {
            notes.add(new DiscoveryNote("SAMPLES_UNAVAILABLE", "The sample passages could not be read"
                    + (resolution.problem() == null ? "" : ": " + resolution.problem().message()) + "."));
            return List.of();
        }
        return retriever.readChunks(resolution, new ArrayList<>(chunkIds));
    }

    private static FoundPassage passageOf(List<FoundPassage> read, UUID chunk) {
        return read.stream().filter(p -> p.chunkIds().contains(chunk)).findFirst().orElse(null);
    }

    /** The samples of the section pairs, by {@code sectionOfA:sectionOfB}, the chunks oriented as the caller's books. */
    private Map<String, List<Sample>> samples(UUID a, UUID b) {
        boolean aFirst = a.compareTo(b) < 0;
        UUID low = aFirst ? a : b;
        UUID high = aFirst ? b : a;
        Map<String, List<Sample>> samples = new LinkedHashMap<>();
        jdbc.sql("SELECT section_a, section_b, sample_pairs::text FROM section_overlap WHERE book_a = :a AND book_b = :b")
                .param("a", low).param("b", high).query((rs, n) -> {
                    UUID sectionLow = rs.getObject(1, UUID.class);
                    UUID sectionHigh = rs.getObject(2, UUID.class);
                    String key = aFirst ? sectionLow + ":" + sectionHigh : sectionHigh + ":" + sectionLow;
                    List<Sample> list = new ArrayList<>();
                    try {
                        for (JsonNode s : json.readTree(rs.getString(3))) {
                            UUID chunkLow = UUID.fromString(s.path("chunkA").asString());
                            UUID chunkHigh = UUID.fromString(s.path("chunkB").asString());
                            list.add(new Sample(aFirst ? chunkLow : chunkHigh, aFirst ? chunkHigh : chunkLow,
                                    s.path("similarity").asDouble()));
                        }
                    } catch (RuntimeException e) {
                        log.warn("The samples of a section overlap of {} and {} cannot be read: {}", a, b, e.toString());
                    }
                    samples.put(key, list);
                    return null;
                }).list();
        return samples;
    }

    private OverlapBook card(UUID id, boolean ready) {
        return jdbc.sql("SELECT title, authors FROM book_card WHERE book_id = :id").param("id", id)
                .query((rs, n) -> new OverlapBook(id, rs.getString(1), List.of((String[]) rs.getArray(2).getArray()), ready))
                .optional().orElse(new OverlapBook(id, "", List.of(), ready));
    }

    private static double round(double value) {
        return Math.round(value * 1000.0) / 1000.0;
    }

    private static ApiException invalid(String message) {
        return new ApiException(HttpStatus.BAD_REQUEST, "DISCOVERY_INPUT_INVALID", message);
    }
}
