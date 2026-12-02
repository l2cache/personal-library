package com.personallibrary.discovery.internal;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import com.personallibrary.discovery.DiscoveryRun.DiscoveryBook;
import com.personallibrary.discovery.DiscoveryRun.DiscoveryNote;
import com.personallibrary.discovery.GraphViews.ConceptNeighbourhood;
import com.personallibrary.discovery.GraphViews.ConceptNode;
import com.personallibrary.discovery.GraphViews.GraphPlace;
import com.personallibrary.discovery.GraphViews.NeighbourRelation;
import com.personallibrary.discovery.GraphViews.SpeakingBook;
import com.personallibrary.knowledge.KnowledgeGraph;
import com.personallibrary.shared.ApiException;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * A concept in the library's graph: the concepts related to it by the ready books (by type and direction, with how many
 * books state each relation) and the books that speak of it, so that a screen can open the graph node by node.
 */
@Component
class ConceptNeighbourhoodReader {

    static final List<String> TYPES = List.of("PREREQUISITE_OF", "ALTERNATIVE_TO", "PART_OF", "CONTRASTS_WITH");
    static final int DEFAULT_LIMIT = 40;
    static final int MAX_LIMIT = 200;
    /** Books listed with their strongest mention. */
    static final int MAX_BOOKS = 30;
    static final int STATED_BY = 5;

    private final KnowledgeGraph knowledge;
    private final DiscoveryLibrary library;
    private final JdbcClient jdbc;

    ConceptNeighbourhoodReader(KnowledgeGraph knowledge, DiscoveryLibrary library, JdbcClient jdbc) {
        this.knowledge = knowledge;
        this.library = library;
        this.jdbc = jdbc;
    }

    /**
     * @param types comma separated relation types, null or blank for all
     * @param limitParam null for {@value #DEFAULT_LIMIT}: the most relations returned
     * @throws ApiException {@code DISCOVERY_INPUT_INVALID} (400), {@code CONCEPT_NOT_FOUND} (404)
     */
    ConceptNeighbourhood read(UUID id, String types, Integer limitParam) {
        int limit = limitParam == null ? DEFAULT_LIMIT : limitParam;
        if (limit < 1 || limit > MAX_LIMIT) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "DISCOVERY_INPUT_INVALID", "The limit is between 1 and "
                    + MAX_LIMIT);
        }
        List<String> wanted = new ArrayList<>();
        if (types == null || types.isBlank()) {
            wanted.addAll(TYPES);
        } else {
            for (String t : types.split(",")) {
                String type = t.strip().toUpperCase(java.util.Locale.ROOT);
                if (!TYPES.contains(type)) {
                    throw new ApiException(HttpStatus.BAD_REQUEST, "DISCOVERY_INPUT_INVALID", "Unknown relation type '"
                            + t.strip() + "'; the types are " + String.join(", ", TYPES));
                }
                if (!wanted.contains(type)) {
                    wanted.add(type);
                }
            }
        }
        String[] head = jdbc.sql("SELECT name, description FROM concept WHERE id = :id").param("id", id)
                .query((rs, n) -> new String[] {rs.getString(1), rs.getString(2)}).optional()
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "CONCEPT_NOT_FOUND", "No concept " + id));
        List<String> aliases = jdbc.sql("SELECT alias FROM concept_alias WHERE concept_id = :id ORDER BY alias")
                .param("id", id).query(String.class).list();
        DiscoveryLibrary.Snapshot snapshot = library.snapshot();
        UUID[] ready = snapshot.readyIds().toArray(UUID[]::new);

        // relations of the ready books, one row per other concept, type and direction
        record Rel(UUID other, String name, String description, String type, boolean outgoing, UUID[] books, int total) {
        }
        List<Rel> rels = jdbc.sql("""
                SELECT o.id, o.name, o.description, r.type, r.outgoing, array_agg(DISTINCT r.book_id),
                       count(*) OVER ()
                FROM (SELECT type, book_id, from_concept_id = CAST(:id AS uuid) AS outgoing,
                             CASE WHEN from_concept_id = CAST(:id AS uuid) THEN to_concept_id ELSE from_concept_id END AS other
                      FROM concept_relation
                      WHERE (from_concept_id = :id OR to_concept_id = :id) AND book_id = ANY (:ready)
                        AND type = ANY (:types)) r
                JOIN concept o ON o.id = r.other
                GROUP BY o.id, o.name, o.description, r.type, r.outgoing
                ORDER BY count(DISTINCT r.book_id) DESC, r.type, o.name, o.id, r.outgoing LIMIT :limit""")
                .param("id", id).param("ready", ready).param("types", wanted.toArray(String[]::new)).param("limit", limit)
                .query((rs, n) -> new Rel(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), rs.getString(4),
                        rs.getBoolean(5), (UUID[]) rs.getArray(6).getArray(), rs.getInt(7))).list();
        int relationsTotal = rels.isEmpty() ? 0 : rels.get(0).total();
        // count(*) OVER () above counts groups before the limit
        Set<UUID> related = new java.util.LinkedHashSet<>();
        rels.forEach(r -> related.add(r.other()));
        Map<UUID, int[]> stats = new HashMap<>();
        related.add(id);
        jdbc.sql("""
                SELECT concept_id, count(DISTINCT book_id), count(*) FROM concept_mention
                WHERE concept_id = ANY (:ids) AND book_id = ANY (:ready) GROUP BY concept_id""")
                .param("ids", related.toArray(UUID[]::new)).param("ready", ready)
                .query((rs, n) -> stats.put(rs.getObject(1, UUID.class), new int[] {rs.getInt(2), rs.getInt(3)})).list();
        List<ConceptNode> neighbours = new ArrayList<>();
        Map<UUID, ConceptNode> seen = new LinkedHashMap<>();
        List<NeighbourRelation> relations = new ArrayList<>();
        for (Rel r : rels) {
            int[] s = stats.getOrDefault(r.other(), new int[2]);
            seen.computeIfAbsent(r.other(), k -> new ConceptNode(r.other(), r.name(), r.description(), s[0], s[1]));
            List<DiscoveryBook> by = java.util.Arrays.stream(r.books()).map(snapshot.byId()::get)
                    .filter(java.util.Objects::nonNull).sorted(Comparator.comparing(DiscoveryBook::title)
                            .thenComparing(DiscoveryBook::id)).limit(STATED_BY).toList();
            relations.add(new NeighbourRelation(r.outgoing() ? id : r.other(), r.outgoing() ? r.other() : id, r.type(),
                    r.outgoing(), r.books().length, by));
        }
        neighbours.addAll(seen.values());
        int[] own = stats.getOrDefault(id, new int[2]);

        // the ready books that speak of the concept, with their strongest mention
        record Speaking(UUID book, int mentions, GraphPlace place) {
        }
        Map<UUID, Long> generations = new HashMap<>();
        knowledge.readyBooks().forEach(b -> generations.put(b.bookId(), b.readiness().textGeneration()));
        List<Speaking> speaking = jdbc.sql("""
                SELECT DISTINCT ON (m.book_id) m.book_id, count(*) OVER (PARTITION BY m.book_id), m.kind, m.statement,
                       m.pdf_page, s.title, m.text_generation, m.char_start, m.char_end
                FROM concept_mention m LEFT JOIN section s ON s.id = m.section_id
                WHERE m.concept_id = :id AND m.book_id = ANY (:ready)
                ORDER BY m.book_id, %s, m.char_start, m.id""".formatted(BuildsOn.KIND_RANK)).param("id", id)
                .param("ready", ready).query((rs, n) -> {
                    UUID book = rs.getObject(1, UUID.class);
                    long generation = generations.getOrDefault(book, -1L);
                    boolean current = rs.getLong(7) == generation;
                    return new Speaking(book, rs.getInt(2), new GraphPlace(rs.getString(3), rs.getString(4), rs.getInt(5),
                            rs.getString(6), KnowledgeGraph.readerPath(book, rs.getInt(5), current ? rs.getLong(8) : null,
                                    current ? rs.getLong(9) : null, generation)));
                }).list();
        List<SpeakingBook> bookList = speaking.stream().filter(s -> snapshot.byId().containsKey(s.book()))
                .sorted(Comparator.comparingInt(Speaking::mentions).reversed().thenComparing(s -> snapshot.byId()
                        .get(s.book()).title()).thenComparing(Speaking::book)).map(s -> new SpeakingBook(snapshot.byId()
                                .get(s.book()), s.mentions(), s.place().kind(), s.place())).toList();
        int notReady = jdbc.sql("SELECT count(DISTINCT book_id) FROM concept_mention WHERE concept_id = :id AND NOT"
                + " (book_id = ANY (:ready))").param("id", id).param("ready", ready).query(Integer.class).single();

        List<DiscoveryNote> notes = new ArrayList<>();
        if (relations.isEmpty()) {
            notes.add(new DiscoveryNote("NO_RELATIONS", wanted.size() == TYPES.size() ? "No ready book states a relation of"
                    + " this concept to another." : "No ready book states a relation of the types asked for."));
        }
        if (relationsTotal > relations.size()) {
            notes.add(new DiscoveryNote("RELATIONS_LIMITED", relationsTotal + " related concepts and directions exist; the "
                    + relations.size() + " stated by most books are shown."));
        }
        if (bookList.size() > MAX_BOOKS) {
            notes.add(new DiscoveryNote("BOOKS_LIMITED", "The concept is spoken of in " + bookList.size() + " ready books;"
                    + " the " + MAX_BOOKS + " with most mentions are listed."));
        }
        if (bookList.isEmpty()) {
            notes.add(new DiscoveryNote("NO_READY_BOOK_SPEAKS_OF_IT", notReady == 0 ? "No book speaks of this concept any"
                    + " more." : "Only books that are not ready for discovery speak of this concept."));
        }
        if (notReady > 0) {
            notes.add(new DiscoveryNote("BOOKS_NOT_READY", notReady + " books that speak of it are not ready for discovery"
                    + " and are not used."));
        }
        return new ConceptNeighbourhood(new ConceptNode(id, head[0], head[1], own[0], own[1]),
                aliases, neighbours, relations, relationsTotal, bookList.stream().limit(MAX_BOOKS).toList(),
                bookList.size(), notReady, notes);
    }
}
