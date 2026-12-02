package com.personallibrary.discovery.internal;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.personallibrary.catalog.BookService;
import com.personallibrary.discovery.DiscoveryRun.DiscoveryBook;
import com.personallibrary.discovery.DiscoveryRun.DiscoveryNote;
import com.personallibrary.discovery.GraphViews.BookConceptGraph;
import com.personallibrary.discovery.GraphViews.BookConceptNode;
import com.personallibrary.discovery.GraphViews.ConceptEdge;
import com.personallibrary.discovery.GraphViews.GraphPlace;
import com.personallibrary.knowledge.KnowledgeGraph;
import com.personallibrary.shared.ApiException;
import com.personallibrary.shared.BookId;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * The concept map of one book: the concepts it speaks of most and the relations it states between them. A book that is
 * not ready for discovery has no map yet (its concepts may still be rewritten by the stages that are running).
 */
@Component
class BookConceptGraphReader {

    static final int DEFAULT_LIMIT = 60;
    static final int MAX_LIMIT = 200;

    private final BookService books;
    private final DiscoveryLibrary library;
    private final BuildsOn places;
    private final KnowledgeGraph knowledge;
    private final JdbcClient jdbc;

    BookConceptGraphReader(BookService books, DiscoveryLibrary library, BuildsOn places, KnowledgeGraph knowledge,
            JdbcClient jdbc) {
        this.books = books;
        this.library = library;
        this.places = places;
        this.knowledge = knowledge;
        this.jdbc = jdbc;
    }

    /**
     * @param limitParam null for {@value #DEFAULT_LIMIT}
     * @throws ApiException {@code DISCOVERY_INPUT_INVALID} (400), {@code BOOK_NOT_FOUND} (404)
     */
    BookConceptGraph read(UUID id, Integer limitParam) {
        books.requireExists(new BookId(id));
        int limit = limitParam == null ? DEFAULT_LIMIT : limitParam;
        if (limit < 1 || limit > MAX_LIMIT) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "DISCOVERY_INPUT_INVALID", "The limit is between 1 and "
                    + MAX_LIMIT);
        }
        String title = jdbc.sql("SELECT title FROM book_card WHERE book_id = :id").param("id", id).query(String.class)
                .optional().orElse("");
        DiscoveryLibrary.Snapshot snapshot = library.snapshot();
        DiscoveryBook self = snapshot.byId().get(id);
        if (self == null) {
            return new BookConceptGraph(id, title, false, false, 0, 0, List.of(), List.of(), List.of(new DiscoveryNote(
                    "BOOK_NOT_READY", "This book is not ready for discovery yet (its concepts, references and overlaps"
                            + " have not been worked out), so its concept map is not drawn.")));
        }
        UUID[] ready = snapshot.readyIds().toArray(UUID[]::new);
        int concepts = jdbc.sql("SELECT count(DISTINCT concept_id) FROM concept_mention WHERE book_id = :id")
                .param("id", id).query(Integer.class).single();
        int relations = jdbc.sql("SELECT count(*) FROM concept_relation WHERE book_id = :id").param("id", id)
                .query(Integer.class).single();
        record Top(UUID id, String name, String description, int mentions, Map<String, Integer> kinds) {
        }
        List<Top> top = jdbc.sql("""
                SELECT c.id, c.name, c.description, count(*), count(*) FILTER (WHERE m.kind = 'DEFINES'),
                       count(*) FILTER (WHERE m.kind = 'EXPLAINS'), count(*) FILTER (WHERE m.kind = 'APPLIES'),
                       count(*) FILTER (WHERE m.kind = 'CRITIQUES'), count(*) FILTER (WHERE m.kind = 'MENTIONS')
                FROM concept_mention m JOIN concept c ON c.id = m.concept_id WHERE m.book_id = :id
                GROUP BY c.id, c.name, c.description ORDER BY count(*) DESC, c.name, c.id LIMIT :limit""")
                .param("id", id).param("limit", limit).query((rs, n) -> {
                    Map<String, Integer> kinds = new LinkedHashMap<>();
                    String[] names = {"DEFINES", "EXPLAINS", "APPLIES", "CRITIQUES", "MENTIONS"};
                    for (int i = 0; i < names.length; i++) {
                        if (rs.getInt(5 + i) > 0) {
                            kinds.put(names[i], rs.getInt(5 + i));
                        }
                    }
                    return new Top(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), rs.getInt(4), kinds);
                }).list();
        UUID[] ids = top.stream().map(Top::id).toArray(UUID[]::new);
        Map<UUID, Integer> others = new HashMap<>();
        if (ids.length > 0) {
            jdbc.sql("""
                    SELECT concept_id, count(DISTINCT book_id) FROM concept_mention
                    WHERE concept_id = ANY (:ids) AND book_id = ANY (:ready) AND book_id <> :id GROUP BY concept_id""")
                    .param("ids", ids).param("ready", ready).param("id", id)
                    .query((rs, n) -> others.put(rs.getObject(1, UUID.class), rs.getInt(2))).list();
        }
        Map<String, GraphPlace> where = places.places(java.util.Collections.nCopies(ids.length, id), List.of(ids), knowledge);
        List<BookConceptNode> nodes = new ArrayList<>();
        for (Top t : top) {
            GraphPlace place = where.get(id + "/" + t.id());
            nodes.add(new BookConceptNode(t.id(), t.name(), t.description(), t.mentions(), place.kind(), t.kinds(),
                    others.getOrDefault(t.id(), 0), place));
        }
        List<ConceptEdge> edges = ids.length == 0 ? List.of() : jdbc.sql("""
                SELECT r.from_concept_id, r.to_concept_id, r.type,
                       (SELECT count(DISTINCT o.book_id) FROM concept_relation o WHERE o.from_concept_id = r.from_concept_id
                        AND o.to_concept_id = r.to_concept_id AND o.type = r.type AND o.book_id <> r.book_id
                        AND o.book_id = ANY (:ready))
                FROM concept_relation r
                WHERE r.book_id = :id AND r.from_concept_id = ANY (:ids) AND r.to_concept_id = ANY (:ids)
                ORDER BY r.type, r.from_concept_id, r.to_concept_id""").param("id", id).param("ids", ids)
                .param("ready", ready).query((rs, n) -> new ConceptEdge(rs.getObject(1, UUID.class),
                        rs.getObject(2, UUID.class), rs.getString(3), rs.getInt(4))).list();
        List<DiscoveryNote> notes = new ArrayList<>();
        if (concepts > nodes.size()) {
            notes.add(new DiscoveryNote("CONCEPTS_LIMITED", "The book speaks of " + concepts + " concepts; the " + nodes.size()
                    + " with most mentions are shown (" + edges.size() + " of its " + relations + " relations lie between"
                    + " them)."));
        }
        if (concepts == 0) {
            notes.add(new DiscoveryNote("NO_CONCEPTS", "No concept was recorded for this book."));
        } else if (edges.isEmpty()) {
            notes.add(new DiscoveryNote("NO_RELATIONS_SHOWN", relations == 0 ? "The book states no relation between"
                    + " concepts." : "None of the book's " + relations + " relations lies between the concepts shown."));
        }
        if (self.partial()) {
            notes.add(new DiscoveryNote("BOOK_PARTLY_READ", "The book was read only in part (" + self.gaps()
                    + " parts unreadable, " + self.skipped() + " left unread of " + self.parts() + "): its concept map may"
                    + " be incomplete."));
        }
        return new BookConceptGraph(id, title, true, self.partial(), concepts, relations, nodes, edges, notes);
    }
}
