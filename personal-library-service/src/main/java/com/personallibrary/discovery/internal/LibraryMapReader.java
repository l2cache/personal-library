package com.personallibrary.discovery.internal;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import com.personallibrary.discovery.DiscoveryRun.DiscoveryBook;
import com.personallibrary.discovery.DiscoveryRun.DiscoveryNote;
import com.personallibrary.discovery.GraphViews.EdgeCut;
import com.personallibrary.discovery.GraphViews.GraphBook;
import com.personallibrary.discovery.GraphViews.GraphCategory;
import com.personallibrary.discovery.GraphViews.GraphCollection;
import com.personallibrary.discovery.GraphViews.GraphEdge;
import com.personallibrary.discovery.GraphViews.LibraryMap;
import com.personallibrary.discovery.GraphViews.MapCut;
import com.personallibrary.organization.CategoryService;
import com.personallibrary.organization.CollectionMembership;
import com.personallibrary.organization.CollectionService;
import com.personallibrary.shared.ApiException;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * The library as a graph of books: the books ready for discovery (optionally in a collection and a category) and what
 * relates two of them. All of it is computed from the stored graph at the moment of the request, with no model call, and
 * cut to what can be drawn: the strongest {@code perBook} edges of each undirected kind per book, and the strongest
 * citations and builds-on edges above a floor.
 */
@Component
class LibraryMapReader {

    static final List<String> KINDS = List.of("OVERLAP", "SHARED_CONCEPTS", "CITES", "BUILDS_ON");
    static final int DEFAULT_PER_BOOK = 8;
    static final int MAX_PER_BOOK = 50;
    /** Two books share concepts for the map when at least this many. */
    static final int MIN_SHARED_CONCEPTS = 3;
    /** A builds-on edge needs at least this many distinct prerequisite concepts. */
    static final int MIN_PREREQUISITES = 2;
    /** Prerequisites at which a builds-on edge has strength 1. */
    static final int FULL_PREREQUISITES = 10;
    /** The most edges of one kind sent, strongest first: a drawing and a response have to stay small. */
    static final int MAX_PER_KIND = 1000;

    static final DiscoveryNote STALE = new DiscoveryNote("AGGREGATES_STALE", "The shared concepts, builds-on, overlap and citation"
            + " edges are those of the library as it was a moment ago: the books ready for discovery changed and they are being"
            + " worked out again. Read again shortly for the current ones.");

    private final JdbcClient jdbc;
    private final DiscoveryLibrary library;
    private final CollectionMembership membership;
    private final CollectionService collections;
    private final CategoryService categories;
    private final BookPairs pairs;

    LibraryMapReader(JdbcClient jdbc, DiscoveryLibrary library, CollectionMembership membership,
            CollectionService collections, CategoryService categories, BookPairs pairs) {
        this.jdbc = jdbc;
        this.library = library;
        this.membership = membership;
        this.collections = collections;
        this.categories = categories;
        this.pairs = pairs;
    }

    /**
     * @param kinds comma separated kinds, null or blank for all
     * @throws ApiException {@code DISCOVERY_INPUT_INVALID} (400), {@code COLLECTION_NOT_FOUND}, {@code CATEGORY_NOT_FOUND}
     *                      (404)
     */
    LibraryMap read(UUID collectionId, UUID categoryId, String kinds, Integer perBookParam) {
        Set<String> wanted = parseKinds(kinds);
        int perBook = perBookParam == null ? DEFAULT_PER_BOOK : perBookParam;
        if (perBook < 1 || perBook > MAX_PER_BOOK) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "DISCOVERY_INPUT_INVALID",
                    "perBook is between 1 and " + MAX_PER_BOOK);
        }
        if (categoryId != null) {
            categories.requireExists(categoryId);
        }
        CollectionMembership.Predicate predicate = collectionId == null ? null
                : membership.predicate(collectionId, "book_card.book_id", "scope_");
        DiscoveryLibrary.Snapshot snapshot = library.snapshot();
        UUID[] ready = snapshot.readyIds().toArray(UUID[]::new);
        List<UUID> inScope = ready.length == 0 ? List.of() : scope(ready, categoryId, predicate);
        UUID[] nodes = inScope.toArray(UUID[]::new);

        // the whole library is served from the aggregates kept for it; a part of it (a collection or category) from the pairs
        // among its own books, so no pair of the part is missing because a book's strongest pairs lie outside it
        boolean whole = nodes.length == ready.length;
        BookPairs.Result pairResult = nodes.length > 1 && whole ? pairs.of(snapshot) : null;
        BookPairs.Aggregates aggregates = pairResult != null ? pairResult.aggregates()
                : nodes.length > 1 && (wanted.contains("SHARED_CONCEPTS") || wanted.contains("BUILDS_ON"))
                        ? pairs.scoped(snapshot, nodes) : null;
        // the distinct concepts of a book come with the aggregates; only a book they do not know yet is counted now
        Map<UUID, Integer> conceptCounts = new HashMap<>(aggregates == null ? Map.of() : aggregates.concepts());
        UUID[] unknown = inScope.stream().filter(b -> !conceptCounts.containsKey(b)).toArray(UUID[]::new);
        if (unknown.length > 0) {
            conceptCounts.putAll(BookPairs.concepts(jdbc, unknown));
        }
        Set<UUID> inScopeSet = new java.util.HashSet<>(inScope);
        Map<UUID, List<CategoryService.CategoryRef>> categoryOf = categories.shownCategoriesOf(inScope);
        Map<UUID, List<CollectionService.CollectionRef>> collectionOf = collections.collectionsOf(inScope);
        Map<UUID, String> reading = new HashMap<>();
        if (nodes.length > 0) {
            jdbc.sql("SELECT book_id, reading_status FROM book_card WHERE book_id = ANY (:n)").param("n", nodes)
                    .query((rs, i) -> reading.put(rs.getObject(1, UUID.class), rs.getString(2))).list();
        }
        List<GraphBook> books = new ArrayList<>();
        for (UUID id : inScope) {
            DiscoveryBook b = snapshot.byId().get(id);
            books.add(new GraphBook(id, b.title(), b.authors(),
                    categoryOf.getOrDefault(id, List.of()).stream().map(c -> new GraphCategory(c.id(), c.name())).toList(),
                    collectionOf.getOrDefault(id, List.of()).stream().map(c -> new GraphCollection(c.id(), c.name()))
                            .toList(), b.partial(), b.gaps(), b.skipped(), b.parts(), conceptCounts.getOrDefault(id, 0),
                    reading.get(id)));
        }

        List<GraphEdge> edges = new ArrayList<>();
        List<EdgeCut> cuts = new ArrayList<>();
        if (nodes.length > 1) {
            if (wanted.contains("OVERLAP")) {
                undirected("OVERLAP", overlaps(aggregates, nodes, inScopeSet, whole), perBook, edges, cuts);
            }
            if (wanted.contains("SHARED_CONCEPTS")) {
                undirected("SHARED_CONCEPTS", sharedConcepts(aggregates, inScopeSet), perBook, edges, cuts);
            }
            if (wanted.contains("CITES")) {
                directed("CITES", cites(aggregates, nodes, inScopeSet, whole), edges, cuts);
            }
            if (wanted.contains("BUILDS_ON")) {
                directed("BUILDS_ON", builds(aggregates, inScopeSet), edges, cuts);
            }
        }
        List<DiscoveryNote> notes = new ArrayList<>(snapshot.notes());
        if (!snapshot.ready().isEmpty() && inScope.isEmpty()) {
            notes.add(new DiscoveryNote("NO_BOOKS_IN_SCOPE", "None of the books ready for discovery is in the collection"
                    + " or category asked for."));
        }
        if (pairResult != null && pairResult.stale()) {
            notes.add(STALE);
        }
        int dropped = cuts.stream().mapToInt(c -> c.candidates() - c.kept()).sum();
        if (dropped > 0) {
            notes.add(new DiscoveryNote("EDGES_LIMITED", dropped + " weaker relations between the books are not shown: at"
                    + " most " + perBook + " edges of each undirected kind per book, at most " + MAX_PER_KIND + " edges of"
                    + " each kind."));
        }
        return new LibraryMap(snapshot.coverage(), inScope.size(), books, edges, new MapCut(perBook, MIN_SHARED_CONCEPTS,
                MIN_PREREQUISITES, MAX_PER_KIND, BuildsOn.hub(ready.length), cuts), notes);
    }

    private static Set<String> parseKinds(String kinds) {
        if (kinds == null || kinds.isBlank()) {
            return new LinkedHashSet<>(KINDS);
        }
        Set<String> wanted = new LinkedHashSet<>();
        for (String k : kinds.split(",")) {
            String kind = k.strip().toUpperCase(java.util.Locale.ROOT);
            if (!KINDS.contains(kind)) {
                throw new ApiException(HttpStatus.BAD_REQUEST, "DISCOVERY_INPUT_INVALID", "Unknown kind '" + k.strip()
                        + "'; the kinds are " + String.join(", ", KINDS));
            }
            wanted.add(kind);
        }
        return wanted;
    }

    /** The ready books in the category (with its subcategories) and the collection, in the order they became ready. */
    private List<UUID> scope(UUID[] ready, UUID categoryId, CollectionMembership.Predicate predicate) {
        StringBuilder sql = new StringBuilder("SELECT book_card.book_id FROM book_card WHERE book_card.book_id = ANY"
                + " (:ready)");
        if (categoryId != null) {
            sql.append(" AND book_card.category_ids @> ARRAY[CAST(:category AS uuid)]");
        }
        if (predicate != null) {
            sql.append(" AND ").append(predicate.sql());
        }
        JdbcClient.StatementSpec spec = jdbc.sql(sql.toString()).param("ready", ready);
        if (categoryId != null) {
            spec = spec.param("category", categoryId);
        }
        if (predicate != null) {
            spec = spec.params(predicate.params());
        }
        Set<UUID> inScope = new LinkedHashSet<>(spec.query(UUID.class).list());
        List<UUID> ordered = new ArrayList<>();
        for (UUID id : ready) {
            if (inScope.contains(id)) {
                ordered.add(id);
            }
        }
        return ordered;
    }

    private record Candidate(UUID source, UUID target, double strength, Map<String, Double> evidence) {
    }

    private List<Candidate> overlaps(BookPairs.Aggregates aggregates, UUID[] nodes, Set<UUID> inScope, boolean whole) {
        List<BookPairs.Overlap> rows = whole ? aggregates.overlaps().stream().filter(o -> inScope.contains(o.a())
                && inScope.contains(o.b())).toList() : BookPairs.overlaps(jdbc, nodes);
        return rows.stream().map(o -> new Candidate(o.a(), o.b(), o.score(), Map.of("sectionPairs",
                (double) o.sectionPairs()))).toList();
    }

    private static List<Candidate> sharedConcepts(BookPairs.Aggregates aggregates, Set<UUID> nodes) {
        List<Candidate> result = new ArrayList<>();
        for (BookPairs.Shared s : aggregates.shared()) {
            if (nodes.contains(s.a()) && nodes.contains(s.b())) {
                result.add(new Candidate(s.a(), s.b(), s.jaccard(), Map.of("shared", (double) s.shared())));
            }
        }
        return result;
    }

    private List<Candidate> cites(BookPairs.Aggregates aggregates, UUID[] nodes, Set<UUID> inScope, boolean whole) {
        List<BookPairs.Cite> rows = whole ? aggregates.cites().stream().filter(c -> inScope.contains(c.citing())
                && inScope.contains(c.cited())).toList() : BookPairs.cites(jdbc, nodes);
        return rows.stream().map(c -> new Candidate(c.citing(), c.cited(), 1.0, Map.of("references",
                (double) c.references(), "mentions", (double) c.mentions()))).toList();
    }

    private static List<Candidate> builds(BookPairs.Aggregates aggregates, Set<UUID> nodes) {
        return aggregates.builds().stream().filter(p -> p.weight() >= MIN_PREREQUISITES && nodes.contains(p.builder())
                && nodes.contains(p.foundation())).map(p -> new Candidate(p.builder(), p.foundation(),
                        Math.min(1.0, (double) p.weight() / FULL_PREREQUISITES), Map.of("prerequisites",
                                (double) p.weight()))).toList();
    }

    /** The strongest edges such that no book has more than {@code perBook} of them. */
    private static void undirected(String kind, List<Candidate> candidates, int perBook, List<GraphEdge> edges,
            List<EdgeCut> cuts) {
        Map<UUID, Integer> degree = new HashMap<>();
        int kept = 0;
        for (Candidate c : candidates.stream().sorted(Comparator.comparingDouble(Candidate::strength).reversed()
                .thenComparing(Candidate::source).thenComparing(Candidate::target)).toList()) {
            if (kept < MAX_PER_KIND && degree.getOrDefault(c.source(), 0) < perBook && degree.getOrDefault(c.target(), 0) < perBook) {
                degree.merge(c.source(), 1, Integer::sum);
                degree.merge(c.target(), 1, Integer::sum);
                edges.add(new GraphEdge(c.source(), c.target(), kind, false, c.strength(), c.evidence()));
                kept++;
            }
        }
        cuts.add(new EdgeCut(kind, candidates.size(), kept));
    }

    private static void directed(String kind, List<Candidate> candidates, List<GraphEdge> edges, List<EdgeCut> cuts) {
        List<Candidate> top = candidates.stream().sorted(Comparator.comparingDouble(Candidate::strength).reversed()
                .thenComparing(Candidate::source).thenComparing(Candidate::target)).limit(MAX_PER_KIND).toList();
        top.forEach(c -> edges.add(new GraphEdge(c.source(), c.target(), kind, true, c.strength(), c.evidence())));
        cuts.add(new EdgeCut(kind, candidates.size(), top.size()));
    }
}
