package com.personallibrary.discovery;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.personallibrary.discovery.DiscoveryRun.DiscoveryCoverage;
import com.personallibrary.discovery.DiscoveryRun.DiscoveryNote;

import io.swagger.v3.oas.annotations.media.Schema;

/**
 * The results of the four graph reads that a screen draws: the library map, the dependencies of a book, the concept map of
 * a book and the neighbourhood of a concept. Every node is a book that is ready for discovery (or a concept of such
 * books); every result lists what it left out in {@code notes} and in its {@code cut}. Nothing here is stored and no
 * model is asked.
 */
public final class GraphViews {

    private GraphViews() {
    }

    public record GraphCategory(UUID id, String name) {
    }

    public record GraphCollection(UUID id, String name) {
    }

    public record ConceptRef(UUID id, String name) {
    }

    /**
     * A place in a book to open in the reader.
     *
     * @param readerPath opens the reader at the place (highlighted when the book's text is the one the place was found in)
     */
    public record GraphPlace(String kind, String statement, int pdfPage, @Schema(nullable = true) String sectionTitle,
            String readerPath) {
    }

    // ------------------------------------------------------------------------------------------------ library map

    /**
     * A book of the map.
     *
     * @param categories  the categories assigned to the book (not their ancestors)
     * @param collections the manual collections that hold the book (a smart collection holds none by itself)
     * @param partial     the book was read only in part: {@code gaps} parts could not be read, {@code skipped} of
     *                    {@code parts} were left unread
     * @param concepts    distinct concepts the book speaks of
     */
    public record GraphBook(UUID id, String title, List<String> authors, List<GraphCategory> categories,
            List<GraphCollection> collections, boolean partial, int gaps, int skipped, int parts, int concepts,
            String readingStatus) {
        public GraphBook {
            authors = List.copyOf(authors);
            categories = List.copyOf(categories);
            collections = List.copyOf(collections);
        }
    }

    /**
     * A relation between two books.
     *
     * <p>{@code kind} {@code OVERLAP} and {@code SHARED_CONCEPTS} are undirected ({@code directed} false, {@code source}
     * has the smaller id). {@code CITES}: {@code source} refers to {@code target}. {@code BUILDS_ON}: {@code source}
     * builds on {@code target} (it needs concepts that {@code target} teaches).
     *
     * <p>An edge is identified by {@code (source, target, kind)}; two books can have an edge of each kind (and a
     * {@code CITES} or {@code BUILDS_ON} edge each way).
     *
     * @param strength 0 to 1, comparable within a kind only: the overlap score, the Jaccard index of the two books'
     *                 concepts that tell books apart (those at least two and not too many ready books speak of), 1 for a
     *                 citation, the number of prerequisites over 10 (saturating at 1: ten prerequisites and a hundred
     *                 draw alike; the dependencies view has the number)
     * @param evidence the one number behind it that the strength does not give, to keep the map small: {@code OVERLAP}
     *                 {@code sectionPairs}; {@code SHARED_CONCEPTS} {@code shared}; {@code CITES} {@code references}
     *                 (works of the source that are the target) and {@code mentions}; {@code BUILDS_ON}
     *                 {@code prerequisites} (distinct concepts)
     */
    public record GraphEdge(UUID source, UUID target, String kind, boolean directed, double strength,
            Map<String, Double> evidence) {
        public GraphEdge {
            evidence = Map.copyOf(evidence);
        }
    }

    /** What the map kept of one kind of edge: {@code candidates} found among the books drawn, {@code kept} sent. */
    public record EdgeCut(String kind, int candidates, int kept) {
    }

    /**
     * What the map left out and the rules it cut by.
     *
     * @param perBook         the most edges of each undirected kind a book has
     * @param minPrerequisites the fewest distinct prerequisite concepts of a {@code BUILDS_ON} edge
     * @param maxPerKind     the most edges of each kind sent, strongest first
     * @param hubBooks        a concept spoken of by more than this many books (a share of the library, within bounds) says nothing about which books are alike
     *                        and is not counted in {@code SHARED_CONCEPTS} and {@code BUILDS_ON}
     */
    public record MapCut(int perBook, int minSharedConcepts, int minPrerequisites, int maxPerKind, int hubBooks,
            List<EdgeCut> kinds) {
        public MapCut {
            kinds = List.copyOf(kinds);
        }
    }

    /**
     * The books of the library (ready for discovery, in the collection and category asked for) and what relates them.
     *
     * @param coverage the books of the catalog, the ready ones and the ones not ready (as every discovery query)
     * @param inScope  the books drawn (ready, and in the collection and category when asked)
     */
    public record LibraryMap(DiscoveryCoverage coverage, int inScope, List<GraphBook> nodes, List<GraphEdge> edges,
            MapCut cut, List<DiscoveryNote> notes) {
        public LibraryMap {
            nodes = List.copyOf(nodes);
            edges = List.copyOf(edges);
            notes = List.copyOf(notes);
        }
    }

    // ---------------------------------------------------------------------------------------------- dependencies

    /**
     * A book of the dependency drawing.
     *
     * @param layer 0 the book asked about; -1 the books it builds on, -2 the books they build on; 1 the books that build
     *              on it, 2 the books that build on those (a book that is in several layers is in the nearest)
     */
    public record DependencyBook(UUID id, String title, List<String> authors, int layer, boolean partial, int gaps,
            int skipped, int parts) {
        public DependencyBook {
            authors = List.copyOf(authors);
        }
    }

    /**
     * One prerequisite behind a {@code BUILDS_ON} edge: the concept the source needs ({@code neededFor} is the concept of
     * the source that has it as a prerequisite), where the target teaches it and where the source needs it.
     */
    public record PrerequisiteEvidence(ConceptRef prerequisite, ConceptRef neededFor, int statedBy, GraphPlace taughtIn,
            GraphPlace neededIn) {
    }

    /** A work the source cites and the library has: how the source names it and where it does. */
    public record CitedWork(String title, @Schema(nullable = true) Integer year, int mentions,
            @Schema(nullable = true) String readerPath) {
    }

    /**
     * @param weight   {@code BUILDS_ON}: distinct prerequisite concepts; {@code CITES}: works of the source that are the
     *                 target
     * @param evidence the strongest prerequisites ({@code BUILDS_ON}), at most 5 of {@code weight}
     * @param works    the cited works ({@code CITES})
     */
    public record DependencyEdge(UUID source, UUID target, String kind, int weight, double strength,
            List<PrerequisiteEvidence> evidence, List<CitedWork> works) {
        public DependencyEdge {
            evidence = List.copyOf(evidence);
            works = List.copyOf(works);
        }
    }

    /**
     * The books a book builds on and the books that build on it. {@code ready} is false when the book is not ready for
     * discovery: then nothing is drawn but the book and a note says why.
     */
    public record BookDependencies(UUID bookId, boolean ready, int depth, List<DependencyBook> nodes,
            List<DependencyEdge> edges, List<DiscoveryNote> notes) {
        public BookDependencies {
            nodes = List.copyOf(nodes);
            edges = List.copyOf(edges);
            notes = List.copyOf(notes);
        }
    }

    // ------------------------------------------------------------------------------------------- concept map

    /**
     * A concept of a book's map.
     *
     * @param kind       the strongest way the book speaks of it ({@code DEFINES} before {@code EXPLAINS}, {@code APPLIES},
     *                   {@code CRITIQUES}, {@code MENTIONS})
     * @param kinds      mentions by kind
     * @param otherBooks other ready books that speak of the concept
     * @param place      the strongest mention
     */
    public record BookConceptNode(UUID id, String name, @Schema(nullable = true) String description, int mentions,
            String kind, Map<String, Integer> kinds, int otherBooks, GraphPlace place) {
        public BookConceptNode {
            kinds = Map.copyOf(kinds);
        }
    }

    /**
     * A relation the book states. {@code PREREQUISITE_OF}: {@code source} must be understood before {@code target};
     * {@code PART_OF}: {@code source} is a part of {@code target}; {@code ALTERNATIVE_TO} and {@code CONTRASTS_WITH} are
     * symmetric (the direction is the one stored).
     *
     * @param statedByOthers other ready books that state the same relation
     */
    public record ConceptEdge(UUID source, UUID target, String type, int statedByOthers) {
    }

    /**
     * The concept map of a book: its concepts with the most mentions and the relations it states between them.
     *
     * @param concepts  all concepts the book speaks of; {@code nodes} are the most mentioned of them
     * @param relations all relations the book states; {@code edges} are those between the concepts shown
     */
    public record BookConceptGraph(UUID bookId, String title, boolean ready, boolean partial, int concepts,
            int relations, List<BookConceptNode> nodes, List<ConceptEdge> edges, List<DiscoveryNote> notes) {
        public BookConceptGraph {
            nodes = List.copyOf(nodes);
            edges = List.copyOf(edges);
            notes = List.copyOf(notes);
        }
    }

    // ------------------------------------------------------------------------------------ concept neighbourhood

    /** A concept and how widely the ready books speak of it. */
    public record ConceptNode(UUID id, String name, @Schema(nullable = true) String description, int books, int mentions) {
    }

    /**
     * A relation between the concept asked about and another.
     *
     * @param outgoing the concept asked about is {@code source}; otherwise it is {@code target}
     * @param books    ready books that state the relation
     * @param statedBy the first of them, at most 5
     */
    public record NeighbourRelation(UUID source, UUID target, String type, boolean outgoing, int books,
            List<DiscoveryRun.DiscoveryBook> statedBy) {
        public NeighbourRelation {
            statedBy = List.copyOf(statedBy);
        }
    }

    /** A ready book that speaks of the concept. */
    public record SpeakingBook(DiscoveryRun.DiscoveryBook book, int mentions, String kind, GraphPlace place) {
    }

    /**
     * The concept, the concepts related to it in the ready books and the books that speak of it.
     *
     * @param neighbours    the related concepts of {@code relations} (most books first), without the concept itself
     * @param relationsTotal relations of the concept in the ready books before the limit
     * @param books         the books with most mentions first; {@code booksTotal} counts all of them
     * @param aliases       the other names of the concept
     */
    public record ConceptNeighbourhood(ConceptNode concept, List<String> aliases, List<ConceptNode> neighbours,
            List<NeighbourRelation> relations, int relationsTotal, List<SpeakingBook> books, int booksTotal,
            int booksNotReady, List<DiscoveryNote> notes) {
        public ConceptNeighbourhood {
            aliases = List.copyOf(aliases);
            neighbours = List.copyOf(neighbours);
            relations = List.copyOf(relations);
            books = List.copyOf(books);
            notes = List.copyOf(notes);
        }
    }
}
