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
import com.personallibrary.discovery.DiscoveryRun.DiscoveryBook;
import com.personallibrary.discovery.DiscoveryRun.DiscoveryNote;
import com.personallibrary.discovery.GraphViews.BookDependencies;
import com.personallibrary.discovery.GraphViews.CitedWork;
import com.personallibrary.discovery.GraphViews.DependencyBook;
import com.personallibrary.discovery.GraphViews.DependencyEdge;
import com.personallibrary.knowledge.KnowledgeGraph;
import com.personallibrary.shared.ApiException;
import com.personallibrary.shared.BookId;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * Which books a book builds on and which build on it (see {@link BuildsOn}), up to {@value #MAX_DEPTH} layers each way,
 * with the prerequisites behind every edge and the citations between the books drawn. Each book expands to its strongest
 * {@value #PER_BOOK} neighbours and the drawing holds at most {@value #MAX_NODES} books; what is left out is said in a note.
 */
@Component
class DependenciesReader {

    static final int DEFAULT_DEPTH = 1;
    static final int MAX_DEPTH = 2;
    static final int PER_BOOK = 12;
    static final int MAX_NODES = 60;
    /** Edges whose prerequisites are listed. */
    static final int MAX_WITH_EVIDENCE = 24;

    private final BookService books;
    private final KnowledgeGraph knowledge;
    private final DiscoveryLibrary library;
    private final BuildsOn buildsOn;
    private final BookPairs bookPairs;
    private final JdbcClient jdbc;

    DependenciesReader(BookService books, KnowledgeGraph knowledge, DiscoveryLibrary library, BuildsOn buildsOn,
            BookPairs bookPairs, JdbcClient jdbc) {
        this.books = books;
        this.knowledge = knowledge;
        this.library = library;
        this.buildsOn = buildsOn;
        this.bookPairs = bookPairs;
        this.jdbc = jdbc;
    }

    /**
     * @param depth null for 1
     * @throws ApiException {@code DISCOVERY_INPUT_INVALID} (400), {@code BOOK_NOT_FOUND} (404)
     */
    BookDependencies read(UUID id, Integer depthParam) {
        books.requireExists(new BookId(id));
        int depth = depthParam == null ? DEFAULT_DEPTH : depthParam;
        if (depth < 1 || depth > MAX_DEPTH) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "DISCOVERY_INPUT_INVALID", "The depth is between 1 and "
                    + MAX_DEPTH);
        }
        DiscoveryLibrary.Snapshot snapshot = library.snapshot();
        DiscoveryBook self = snapshot.byId().get(id);
        if (self == null) {
            DiscoveryBook card = jdbc.sql("SELECT title, authors FROM book_card WHERE book_id = :id").param("id", id)
                    .query((rs, n) -> new DiscoveryBook(id, rs.getString(1), List.of((String[]) rs.getArray(2).getArray()),
                            false, 0, 0, 0, null)).optional().orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND,
                                    "BOOK_NOT_FOUND", "There is no book " + id));
            return new BookDependencies(id, false, depth, List.of(new DependencyBook(id, card.title(), card.authors(), 0,
                    false, 0, 0, 0)), List.of(), List.of(new DiscoveryNote("BOOK_NOT_READY", "This book is not ready for"
                            + " discovery yet (its concepts, references and overlaps have not been worked out), so"
                            + " nothing is known about what it builds on or what builds on it.")));
        }
        UUID[] ready = snapshot.readyIds().toArray(UUID[]::new);
        Map<UUID, Integer> layers = new LinkedHashMap<>();
        layers.put(id, 0);
        Map<String, BuildsOn.Pair> kept = new LinkedHashMap<>();
        List<DiscoveryNote> notes = new ArrayList<>();
        int cutBooks = 0;
        boolean nodesFull = false;

        BookPairs.Result pairResult = ready.length < 2 ? null : bookPairs.of(snapshot);
        // aggregates of an earlier set of ready books may name books that are not ready now
        List<BuildsOn.Pair> all = pairResult == null ? List.of() : pairResult.aggregates().builds().stream()
                .filter(p -> snapshot.byId().containsKey(p.builder()) && snapshot.byId().containsKey(p.foundation()))
                .toList();
        if (pairResult != null && pairResult.stale()) {
            notes.add(LibraryMapReader.STALE);
        }
        Set<UUID> downFrontier = Set.of(id);
        Set<UUID> upFrontier = Set.of(id);
        for (int level = 1; level <= depth; level++) {
            Set<UUID> nextDown = new LinkedHashSet<>();
            Set<UUID> nextUp = new LinkedHashSet<>();
            Set<UUID> downNow = downFrontier;
            Set<UUID> upNow = upFrontier;
            List<BuildsOn.Pair> down = all.stream().filter(p -> downNow.contains(p.builder())).toList();
            List<BuildsOn.Pair> up = all.stream().filter(p -> upNow.contains(p.foundation())).toList();
            for (BuildsOn.Pair p : strongest(down, true, snapshot)) {
                if (!layers.containsKey(p.foundation())) {
                    if (layers.size() >= MAX_NODES) {
                        nodesFull = true;
                        continue;
                    }
                    layers.put(p.foundation(), -level);
                    nextDown.add(p.foundation());
                }
                kept.put(p.builder() + "/" + p.foundation(), p);
            }
            for (BuildsOn.Pair p : strongest(up, false, snapshot)) {
                if (!layers.containsKey(p.builder())) {
                    if (layers.size() >= MAX_NODES) {
                        nodesFull = true;
                        continue;
                    }
                    layers.put(p.builder(), level);
                    nextUp.add(p.builder());
                }
                kept.put(p.builder() + "/" + p.foundation(), p);
            }
            cutBooks += Math.max(0, down.size() - countFor(down, true, snapshot)) + Math.max(0, up.size()
                    - countFor(up, false, snapshot));
            downFrontier = nextDown;
            upFrontier = nextUp;
        }
        if (cutBooks > 0 || nodesFull) {
            notes.add(new DiscoveryNote("DEPENDENCIES_LIMITED", "Each book shows its " + PER_BOOK + " strongest"
                    + " neighbours in each direction and the drawing holds at most " + MAX_NODES + " books; weaker"
                    + " dependencies are not shown."));
        }

        List<BuildsOn.Pair> pairs = new ArrayList<>(kept.values());
        // the evidence costs a statement per edge: the edges of the book asked about first, then the strongest
        List<BuildsOn.Pair> withEvidence = pairs.stream().sorted(Comparator.comparing((BuildsOn.Pair p) -> !p.builder()
                .equals(id) && !p.foundation().equals(id)).thenComparing(Comparator.comparingInt(BuildsOn.Pair::weight)
                        .reversed())).limit(MAX_WITH_EVIDENCE).toList();
        if (withEvidence.size() < pairs.size()) {
            notes.add(new DiscoveryNote("EVIDENCE_LIMITED", "The prerequisites behind an edge are listed for the "
                    + MAX_WITH_EVIDENCE + " strongest edges, those of the book asked about first; the other edges have"
                    + " a weight but no evidence."));
        }
        Map<BuildsOn.Pair, List<com.personallibrary.discovery.GraphViews.PrerequisiteEvidence>> evidence = buildsOn
                .evidence(ready, withEvidence, knowledge);
        List<DependencyEdge> edges = new ArrayList<>();
        for (BuildsOn.Pair p : pairs) {
            edges.add(new DependencyEdge(p.builder(), p.foundation(), "BUILDS_ON", p.weight(),
                    Math.min(1.0, (double) p.weight() / LibraryMapReader.FULL_PREREQUISITES), evidence.getOrDefault(p, List.of()), List.of()));
        }
        edges.addAll(cites(layers.keySet().toArray(UUID[]::new)));
        edges.sort(Comparator.comparing(DependencyEdge::kind).thenComparing(Comparator.comparingInt(
                DependencyEdge::weight).reversed()).thenComparing(DependencyEdge::source).thenComparing(DependencyEdge::target));

        List<DependencyBook> nodes = new ArrayList<>();
        layers.forEach((book, layer) -> {
            DiscoveryBook b = snapshot.byId().get(book);
            nodes.add(new DependencyBook(book, b.title(), b.authors(), layer, b.partial(), b.gaps(), b.skipped(), b.parts()));
        });
        nodes.sort(Comparator.comparingInt(DependencyBook::layer).thenComparing(DependencyBook::title)
                .thenComparing(DependencyBook::id));
        if (edges.isEmpty()) {
            notes.add(new DiscoveryNote("NO_DEPENDENCIES", "No other book teaches what this book needs, needs what this"
                    + " book teaches, or is cited by it or cites it: the graph states no prerequisite relation that"
                    + " links this book to another."));
        }
        if (nodes.stream().anyMatch(DependencyBook::partial)) {
            notes.add(new DiscoveryNote("BOOKS_PARTLY_READ", "Some of the books drawn were read only in part for the"
                    + " knowledge graph, so they may build on or be built on by more books than shown."));
        }
        return new BookDependencies(id, true, depth, nodes, edges, notes);
    }

    /** The {@value #PER_BOOK} strongest pairs for each book that is the focus (the builder going down, the foundation going up). */
    private static List<BuildsOn.Pair> strongest(List<BuildsOn.Pair> pairs, boolean byBuilder, DiscoveryLibrary.Snapshot s) {
        Map<UUID, List<BuildsOn.Pair>> groups = new LinkedHashMap<>();
        for (BuildsOn.Pair p : pairs) {
            groups.computeIfAbsent(byBuilder ? p.builder() : p.foundation(), k -> new ArrayList<>()).add(p);
        }
        List<BuildsOn.Pair> result = new ArrayList<>();
        for (List<BuildsOn.Pair> group : groups.values()) {
            group.stream().sorted(Comparator.comparingInt(BuildsOn.Pair::weight).reversed().thenComparing(p -> s.byId()
                    .get(byBuilder ? p.foundation() : p.builder()).title()).thenComparing(p -> byBuilder ? p.foundation()
                            : p.builder())).limit(PER_BOOK).forEach(result::add);
        }
        return result;
    }

    private static int countFor(List<BuildsOn.Pair> pairs, boolean byBuilder, DiscoveryLibrary.Snapshot s) {
        return strongest(pairs, byBuilder, s).size();
    }

    private List<DependencyEdge> cites(UUID[] nodes) {
        Map<UUID, Long> generations = new LinkedHashMap<>();
        knowledge.readyBooks().forEach(b -> generations.put(b.bookId(), b.readiness().textGeneration()));
        record Row(UUID citing, UUID cited, CitedWork work) {
        }
        List<Row> rows = jdbc.sql("""
                SELECT r.citing_book_id, r.resolved_book_id, r.title, r.year,
                       (SELECT count(*) FROM work_reference_mention m WHERE m.work_reference_id = r.id),
                       f.pdf_page, f.exact, f.char_start, f.char_end, f.text_generation
                FROM work_reference r
                LEFT JOIN LATERAL (SELECT m.pdf_page, m.exact, m.char_start, m.char_end, m.text_generation
                                   FROM work_reference_mention m WHERE m.work_reference_id = r.id
                                   ORDER BY m.exact DESC, m.char_start LIMIT 1) f ON TRUE
                WHERE r.resolution = 'RESOLVED' AND r.citing_book_id = ANY (:n) AND r.resolved_book_id = ANY (:n)
                  AND r.citing_book_id <> r.resolved_book_id ORDER BY r.title, r.id""").param("n", nodes)
                .query((rs, i) -> {
                    UUID citing = rs.getObject(1, UUID.class);
                    String path = null;
                    if (rs.getObject(6) != null) {
                        long generation = generations.getOrDefault(citing, -1L);
                        boolean current = rs.getBoolean(7) && rs.getLong(10) == generation;
                        path = KnowledgeGraph.readerPath(citing, rs.getInt(6), current ? rs.getLong(8) : null,
                                current ? rs.getLong(9) : null, generation);
                    }
                    return new Row(citing, rs.getObject(2, UUID.class), new CitedWork(rs.getString(3),
                            (Integer) rs.getObject(4), rs.getInt(5), path));
                }).list();
        Map<String, List<Row>> grouped = new LinkedHashMap<>();
        rows.forEach(r -> grouped.computeIfAbsent(r.citing() + "/" + r.cited(), k -> new ArrayList<>()).add(r));
        List<DependencyEdge> edges = new ArrayList<>();
        for (List<Row> group : grouped.values()) {
            edges.add(new DependencyEdge(group.get(0).citing(), group.get(0).cited(), "CITES", group.size(), 1.0, List.of(),
                    group.stream().map(Row::work).limit(5).toList()));
        }
        return edges;
    }
}
