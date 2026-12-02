package com.personallibrary.discovery;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/**
 * The four graph reads that a screen draws: the library map, the dependencies of a book, the concept map of a book and the
 * neighbourhood of a concept. Only books ready for discovery are drawn; the direction of "builds on" follows the stored
 * direction of {@code PREREQUISITE_OF}.
 */
class GraphViewsIT extends AbstractDiscoveryIT {

    private static final String[] TEXT = {"First chapter text.", "Second chapter text.", "Third chapter text.",
        "Fourth chapter text."};

    private Book ready(String title) throws Exception {
        return readyBook(title, "Author " + title, TEXT);
    }

    private JsonNode map(String query) throws Exception {
        return getJson("/api/graph/books" + query, 200);
    }

    private static List<String> ids(JsonNode nodes) {
        List<String> ids = new ArrayList<>();
        nodes.forEach(n -> ids.add(n.path("id").asString()));
        return ids;
    }

    private static JsonNode edge(JsonNode result, String kind, Book source, Book target) {
        for (JsonNode e : result.path("edges")) {
            if (e.path("kind").asString().equals(kind) && e.path("source").asString().equals(source.id().toString())
                    && e.path("target").asString().equals(target.id().toString())) {
                return e;
            }
        }
        return null;
    }

    /** B needs two prerequisites that A teaches (and B does not teach). */
    private void builds(Book b, Book a) {
        for (int i = 0; i < 2; i++) {
            UUID x = concept("prerequisite " + i + " " + UUID.randomUUID());
            UUID y = concept("advanced " + i + " " + UUID.randomUUID());
            mention(x, a, i, "DEFINES", "A defines x");
            mention(y, b, i, "EXPLAINS", "B explains y");
            prerequisite(x, y, a, i);
        }
    }

    private int concepts = 0;

    private void share(Book a, Book b, int count) {
        for (int i = 0; i < count; i++) {
            UUID c = concept("shared " + (concepts++) + " " + UUID.randomUUID());
            mention(c, a, i % 4, "MENTIONS", "a");
            mention(c, b, i % 4, "MENTIONS", "b");
        }
    }

    private void cites(Book citing, Book cited) {
        jdbc.update("""
                INSERT INTO work_reference (id, citing_book_id, normalized_key, title, raw_text, resolution, resolved_book_id)
                VALUES (gen_random_uuid(), ?, ?, 'The cited', 'The cited', 'RESOLVED', ?)""", citing.id(),
                "k" + UUID.randomUUID(), cited.id());
    }

    // ------------------------------------------------------------------------------------------- library map

    @Test
    void mapHasTheReadyBooksAndEveryKindOfEdge() throws Exception {
        Book a = ready("Alpha");
        Book b = ready("Beta");
        Book c = ready("Gamma");
        Book notReady = book("Delta", "Author Delta", TEXT);
        Book partial = bookBy("Epsilon", List.of("Author Epsilon"), TEXT);
        ready(partial, 1, 2, 10);
        overlap(a, b, 0.4);
        share(a, b, 4);
        builds(b, a);
        cites(a, c);
        overlap(a, notReady, 0.9);
        share(a, notReady, 5);

        JsonNode result = map("");

        assertThat(ids(result.path("nodes"))).containsExactlyInAnyOrder(a.id().toString(), b.id().toString(),
                c.id().toString(), partial.id().toString());
        assertThat(result.at("/coverage/readyBooks").asInt()).isEqualTo(4);
        assertThat(result.at("/coverage/notReadyCount").asInt()).isEqualTo(1);
        assertThat(codes(result)).contains("BOOKS_NOT_READY");
        JsonNode partialNode = null;
        for (JsonNode n : result.path("nodes")) {
            if (n.path("id").asString().equals(partial.id().toString())) {
                partialNode = n;
            }
        }
        assertThat(partialNode.path("partial").asBoolean()).isTrue();
        assertThat(partialNode.path("skipped").asInt()).isEqualTo(2);

        JsonNode overlapEdge = result.path("edges").valueStream().filter(e -> e.path("kind").asString().equals("OVERLAP"))
                .findFirst().orElseThrow();
        assertThat(overlapEdge.path("directed").asBoolean()).isFalse();
        assertThat(overlapEdge.path("strength").asDouble()).isEqualTo(0.4);
        JsonNode shared = result.path("edges").valueStream().filter(e -> e.path("kind").asString().equals("SHARED_CONCEPTS"))
                .findFirst().orElseThrow();
        assertThat(shared.at("/evidence/shared").asInt()).isEqualTo(4);
        assertThat(shared.path("strength").asDouble()).isGreaterThan(0.0).isLessThanOrEqualTo(1.0);
        JsonNode cite = edge(result, "CITES", a, c);
        assertThat(cite).isNotNull();
        assertThat(cite.path("directed").asBoolean()).isTrue();
        assertThat(edge(result, "CITES", c, a)).isNull();
        JsonNode builds = edge(result, "BUILDS_ON", b, a);
        assertThat(builds).as("B builds on A").isNotNull();
        assertThat(builds.at("/evidence/prerequisites").asInt()).isEqualTo(2);
        assertThat(edge(result, "BUILDS_ON", a, b)).isNull();
        // the book that is not ready is in no edge
        for (JsonNode e : result.path("edges")) {
            assertThat(e.path("source").asString()).isNotEqualTo(notReady.id().toString());
            assertThat(e.path("target").asString()).isNotEqualTo(notReady.id().toString());
        }
    }

    @Test
    void aConceptOfMoreBooksThanTheHubThresholdDoesNotRelateBooksAndTheJaccardCountsTheSameConcepts() throws Exception {
        UUID everywhere = concept("everywhere " + UUID.randomUUID());
        List<Book> crowd = new ArrayList<>();
        for (int i = 0; i < BUILDS_HUB_FLOOR + 2; i++) {
            Book book = ready("Crowd " + i);
            mention(everywhere, book, 0, "MENTIONS", "it is everywhere");
            crowd.add(book);
        }
        Book a = crowd.get(0);
        Book b = crowd.get(1);
        share(a, b, 3);
        // A has concepts of its own that nobody shares: they must not dilute the Jaccard index of the shared ones
        for (int i = 0; i < 6; i++) {
            mention(concept("own " + UUID.randomUUID()), a, i % 4, "MENTIONS", "own");
        }

        JsonNode result = map("?kinds=SHARED_CONCEPTS&perBook=50");

        assertThat(result.path("edges")).as("only A and B share concepts that tell books apart").hasSize(1);
        JsonNode e = result.path("edges").get(0);
        assertThat(e.at("/evidence/shared").asInt()).isEqualTo(3);
        assertThat(e.path("strength").asDouble()).isEqualTo(1.0);
        assertThat(result.at("/cut/hubBooks").asInt()).isEqualTo(BUILDS_HUB_FLOOR);
        assertThat(result.at("/cut/maxPerKind").asInt()).isPositive();
    }

    private static final int BUILDS_HUB_FLOOR = 20;

    @Test
    void theBookAggregatesFollowTheReadinessOfTheBooks() throws Exception {
        Book a = ready("Cached teacher");
        Book b = ready("Cached builder");
        builds(b, a);
        assertThat(edge(map(""), "BUILDS_ON", b, a)).isNotNull();

        // the same books are read again: B now teaches what it needed, and becomes ready again
        jdbc.queryForList("SELECT DISTINCT concept_id FROM concept_mention WHERE book_id = ? AND kind = 'DEFINES'",
                UUID.class, a.id()).forEach(x -> mention(x, b, 3, "EXPLAINS", "B teaches it too"));
        jdbc.update("UPDATE book_discovery_readiness SET ready_at = ready_at + interval '1 minute' WHERE book_id = ?",
                b.id());

        assertThat(edge(map(""), "BUILDS_ON", b, a)).isNull();
    }

    @Test
    void aBookThatTeachesWhatItNeedsDoesNotBuildOnTheOther() throws Exception {
        Book a = ready("Teacher");
        Book b = ready("Peer");
        builds(b, a);
        // B teaches the prerequisites itself as well
        jdbc.queryForList("SELECT DISTINCT concept_id FROM concept_mention WHERE book_id = ? AND kind = 'DEFINES'",
                UUID.class, a.id()).forEach(x -> mention(x, b, 3, "EXPLAINS", "B teaches it too"));

        assertThat(edge(map(""), "BUILDS_ON", b, a)).isNull();
    }

    @Test
    void aBuildsOnEdgeNeedsTwoPrerequisitesAndNameDroppingDoesNotCount() throws Exception {
        Book a = ready("Foundation");
        Book b = ready("Dropper");
        UUID x = concept("prereq " + UUID.randomUUID());
        UUID y = concept("topic " + UUID.randomUUID());
        mention(x, a, 0, "DEFINES", "defined");
        mention(y, b, 0, "MENTIONS", "only mentioned");
        prerequisite(x, y, a, 0);
        UUID x2 = concept("prereq2 " + UUID.randomUUID());
        UUID y2 = concept("topic2 " + UUID.randomUUID());
        mention(x2, a, 1, "EXPLAINS", "explained");
        mention(y2, b, 1, "APPLIES", "applied");
        prerequisite(x2, y2, a, 1);

        // one substantive prerequisite only: below the floor of two
        assertThat(edge(map(""), "BUILDS_ON", b, a)).isNull();
        // but the book's own dependencies show it (floor 1)
        JsonNode dependencies = getJson("/api/books/" + b.id() + "/dependencies", 200);
        assertThat(dependencies.path("edges")).hasSize(1);
        assertThat(dependencies.at("/edges/0/weight").asInt()).isEqualTo(1);
    }

    @Test
    void theMapKeepsTheStrongestEdgesPerBookAndSaysWhatItCut() throws Exception {
        List<Book> books = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            books.add(ready("Clique " + i));
        }
        double score = 0.1;
        for (int i = 0; i < 5; i++) {
            for (int j = i + 1; j < 5; j++) {
                overlap(books.get(i), books.get(j), score);
                score += 0.01;
            }
        }

        JsonNode all = map("?kinds=OVERLAP&perBook=50");
        assertThat(all.path("edges")).hasSize(10);

        JsonNode cut = map("?kinds=OVERLAP&perBook=1");
        assertThat(cut.path("edges").size()).isBetween(1, 2);
        assertThat(cut.path("edges").get(0).path("strength").asDouble()).isEqualTo(0.19, org.assertj.core.data.Offset.offset(1e-9));
        assertThat(cut.at("/cut/perBook").asInt()).isEqualTo(1);
        assertThat(cut.at("/cut/kinds/0/kind").asString()).isEqualTo("OVERLAP");
        assertThat(cut.at("/cut/kinds/0/candidates").asInt()).isEqualTo(10);
        assertThat(cut.at("/cut/kinds/0/kept").asInt()).isEqualTo(cut.path("edges").size());
        assertThat(codes(cut)).contains("EDGES_LIMITED");
        // every book has at most one edge of the kind
        java.util.Map<String, Integer> degree = new java.util.HashMap<>();
        cut.path("edges").forEach(e -> {
            degree.merge(e.path("source").asString(), 1, Integer::sum);
            degree.merge(e.path("target").asString(), 1, Integer::sum);
        });
        assertThat(degree.values()).allMatch(d -> d <= 1);
    }

    @Test
    void kindsSelectWhatIsComputed() throws Exception {
        Book a = ready("One");
        Book b = ready("Two");
        overlap(a, b, 0.5);
        share(a, b, 3);

        JsonNode only = map("?kinds=shared_concepts");

        assertThat(only.path("edges")).hasSize(1);
        assertThat(only.at("/edges/0/kind").asString()).isEqualTo("SHARED_CONCEPTS");
        assertThat(only.at("/cut/kinds")).hasSize(1);
        assertThat(getJson("/api/graph/books?kinds=OVERLAP,NONSENSE", 400).path("code").asString())
                .isEqualTo("DISCOVERY_INPUT_INVALID");
        assertThat(getJson("/api/graph/books?perBook=0", 400).path("code").asString()).isEqualTo("DISCOVERY_INPUT_INVALID");
    }

    @Test
    void theMapCanBeLimitedToACollectionAndACategory() throws Exception {
        Book a = ready("In");
        Book b = ready("Also in");
        Book c = ready("Outside");
        overlap(a, b, 0.3);
        overlap(a, c, 0.3);
        String collection = library.post("/api/collections", "{\"name\":\"Graph " + System.nanoTime()
                + "\",\"kind\":\"MANUAL\"}", 201).get("id").asString();
        library.put("/api/collections/" + collection + "/books/" + a.id(), "{}", 200);
        library.put("/api/collections/" + collection + "/books/" + b.id(), "{}", 200);
        UUID category = category("Graph category", a, c);

        JsonNode inCollection = map("?collectionId=" + collection);
        assertThat(ids(inCollection.path("nodes"))).containsExactlyInAnyOrder(a.id().toString(), b.id().toString());
        assertThat(inCollection.path("edges")).hasSize(1);
        assertThat(inCollection.at("/nodes/0/collections/0/name").asString()).startsWith("Graph ");
        assertThat(inCollection.path("inScope").asInt()).isEqualTo(2);
        assertThat(inCollection.at("/coverage/readyBooks").asInt()).isEqualTo(3);

        JsonNode inCategory = map("?categoryId=" + category);
        assertThat(ids(inCategory.path("nodes"))).containsExactlyInAnyOrder(a.id().toString(), c.id().toString());
        JsonNode node = inCategory.path("nodes").valueStream().filter(n -> n.path("id").asString().equals(a.id().toString()))
                .findFirst().orElseThrow();
        assertThat(node.at("/categories/0/id").asString()).isEqualTo(category.toString());

        JsonNode both = map("?collectionId=" + collection + "&categoryId=" + category);
        assertThat(ids(both.path("nodes"))).containsExactly(a.id().toString());

        assertThat(getJson("/api/graph/books?collectionId=" + UUID.randomUUID(), 404).path("code").asString())
                .isEqualTo("COLLECTION_NOT_FOUND");
        assertThat(getJson("/api/graph/books?categoryId=" + UUID.randomUUID(), 404).path("code").asString())
                .isEqualTo("CATEGORY_NOT_FOUND");
    }

    @Test
    void anEmptyLibraryAndAnEmptyScopeSayWhy() throws Exception {
        JsonNode empty = map("");
        assertThat(empty.path("nodes")).isEmpty();
        assertThat(codes(empty)).contains("NO_READY_BOOKS");

        Book a = ready("Lonely");
        String collection = library.post("/api/collections", "{\"name\":\"Empty " + System.nanoTime()
                + "\",\"kind\":\"MANUAL\"}", 201).get("id").asString();
        JsonNode none = map("?collectionId=" + collection);
        assertThat(none.path("nodes")).isEmpty();
        assertThat(codes(none)).contains("NO_BOOKS_IN_SCOPE");
        assertThat(a).isNotNull();
    }

    // ------------------------------------------------------------------------------------------- dependencies

    @Test
    void dependenciesFollowTheDirectionOfThePrerequisite() throws Exception {
        Book a = ready("Basics");
        Book b = ready("Intermediate");
        Book c = ready("Advanced");
        builds(b, a);
        builds(c, b);
        cites(c, b);

        JsonNode fromB = getJson("/api/books/" + b.id() + "/dependencies", 200);
        assertThat(fromB.path("ready").asBoolean()).isTrue();
        assertThat(fromB.path("depth").asInt()).isEqualTo(1);
        assertThat(layerOf(fromB, a)).isEqualTo(-1);
        assertThat(layerOf(fromB, b)).isEqualTo(0);
        assertThat(layerOf(fromB, c)).isEqualTo(1);
        JsonNode down = edge(fromB, "BUILDS_ON", b, a);
        assertThat(down).isNotNull();
        assertThat(down.path("weight").asInt()).isEqualTo(2);
        assertThat(edge(fromB, "BUILDS_ON", a, b)).isNull();
        JsonNode evidence = down.path("evidence").get(0);
        assertThat(evidence.at("/taughtIn/readerPath").asString()).startsWith("/books/" + a.id() + "/read?page=");
        assertThat(evidence.at("/neededIn/readerPath").asString()).startsWith("/books/" + b.id() + "/read?page=");
        assertThat(evidence.at("/taughtIn/kind").asString()).isEqualTo("DEFINES");
        assertThat(evidence.at("/prerequisite/name").asString()).startsWith("prerequisite");
        assertThat(evidence.at("/neededFor/name").asString()).startsWith("advanced");
        JsonNode cite = edge(fromB, "CITES", c, b);
        assertThat(cite).isNotNull();
        assertThat(cite.at("/works/0/title").asString()).isEqualTo("The cited");

        // from the top, one layer reaches only B; two layers reach A
        JsonNode fromC = getJson("/api/books/" + c.id() + "/dependencies", 200);
        assertThat(layerOf(fromC, b)).isEqualTo(-1);
        assertThat(layerOf(fromC, a)).isEqualTo(Integer.MIN_VALUE);
        JsonNode deep = getJson("/api/books/" + c.id() + "/dependencies?depth=2", 200);
        assertThat(layerOf(deep, a)).isEqualTo(-2);
        assertThat(edge(deep, "BUILDS_ON", b, a)).isNotNull();

        JsonNode fromA = getJson("/api/books/" + a.id() + "/dependencies?depth=2", 200);
        assertThat(layerOf(fromA, b)).isEqualTo(1);
        assertThat(layerOf(fromA, c)).isEqualTo(2);
    }

    private static int layerOf(JsonNode result, Book book) {
        for (JsonNode n : result.path("nodes")) {
            if (n.path("id").asString().equals(book.id().toString())) {
                return n.path("layer").asInt();
            }
        }
        return Integer.MIN_VALUE;
    }

    @Test
    void dependenciesIgnoreBooksThatAreNotReadyAndRejectBadInput() throws Exception {
        Book a = ready("Ready foundation");
        Book b = ready("Ready builder");
        Book hidden = book("Hidden builder", "Author Hidden", TEXT);
        builds(b, a);
        builds(hidden, a);

        JsonNode fromA = getJson("/api/books/" + a.id() + "/dependencies", 200);
        assertThat(layerOf(fromA, hidden)).isEqualTo(Integer.MIN_VALUE);
        assertThat(layerOf(fromA, b)).isEqualTo(1);

        JsonNode notReady = getJson("/api/books/" + hidden.id() + "/dependencies", 200);
        assertThat(notReady.path("ready").asBoolean()).isFalse();
        assertThat(notReady.path("edges")).isEmpty();
        assertThat(notReady.path("nodes")).hasSize(1);
        assertThat(codes(notReady)).containsExactly("BOOK_NOT_READY");

        assertThat(getJson("/api/books/" + a.id() + "/dependencies?depth=3", 400).path("code").asString())
                .isEqualTo("DISCOVERY_INPUT_INVALID");
        assertThat(getJson("/api/books/" + UUID.randomUUID() + "/dependencies", 404).path("code").asString())
                .isEqualTo("BOOK_NOT_FOUND");
        Book lonely = ready("Lonely one");
        assertThat(codes(getJson("/api/books/" + lonely.id() + "/dependencies", 200))).contains("NO_DEPENDENCIES");
    }

    @Test
    void aFoundationTeachesWhenAnotherBookStatesTheRelation() throws Exception {
        // the relation is stated by a third book; it still links the two books that teach and need the concepts
        Book a = ready("Teaches");
        Book b = ready("Needs");
        Book third = ready("States the relation");
        for (int i = 0; i < 2; i++) {
            UUID x = concept("px " + i + UUID.randomUUID());
            UUID y = concept("py " + i + UUID.randomUUID());
            mention(x, a, i, "EXPLAINS", "explained");
            mention(y, b, i, "APPLIES", "applied");
            prerequisite(x, y, third, i);
        }
        JsonNode result = getJson("/api/books/" + b.id() + "/dependencies", 200);
        assertThat(edge(result, "BUILDS_ON", b, a)).isNotNull();
        assertThat(edge(map(""), "BUILDS_ON", b, a)).isNotNull();
    }

    // ------------------------------------------------------------------------------------------- concept map

    @Test
    void theConceptMapHasTheMostMentionedConceptsAndTheRelationsBetweenThem() throws Exception {
        Book a = ready("Mapped");
        Book other = ready("Other");
        UUID big = concept("big concept " + UUID.randomUUID());
        UUID mid = concept("mid concept " + UUID.randomUUID());
        UUID small = concept("small concept " + UUID.randomUUID());
        for (int i = 0; i < 3; i++) {
            mention(big, a, i, i == 0 ? "MENTIONS" : "EXPLAINS", "big " + i);
        }
        mention(big, a, 3, "DEFINES", "big defined");
        mention(mid, a, 0, "APPLIES", "mid");
        mention(mid, a, 1, "APPLIES", "mid again");
        mention(small, a, 2, "MENTIONS", "small");
        mention(big, other, 0, "EXPLAINS", "big elsewhere");
        prerequisite(mid, big, a, 0);
        jdbc.update("""
                INSERT INTO concept_relation (id, from_concept_id, to_concept_id, type, book_id, evidence_chunk_id)
                VALUES (?, ?, ?, 'PART_OF', ?, ?)""", UUID.randomUUID(), small, big, a.id(), a.seeded().chunkIds().get(2));
        prerequisite(mid, big, other, 0);

        JsonNode graph = getJson("/api/books/" + a.id() + "/concept-graph", 200);

        assertThat(graph.path("ready").asBoolean()).isTrue();
        assertThat(graph.path("concepts").asInt()).isEqualTo(3);
        assertThat(graph.path("relations").asInt()).isEqualTo(2);
        assertThat(graph.path("nodes")).hasSize(3);
        assertThat(graph.at("/nodes/0/id").asString()).isEqualTo(big.toString());
        assertThat(graph.at("/nodes/0/mentions").asInt()).isEqualTo(4);
        assertThat(graph.at("/nodes/0/kind").asString()).isEqualTo("DEFINES");
        assertThat(graph.at("/nodes/0/kinds/EXPLAINS").asInt()).isEqualTo(2);
        assertThat(graph.at("/nodes/0/otherBooks").asInt()).isEqualTo(1);
        assertThat(graph.at("/nodes/0/place/readerPath").asString()).startsWith("/books/" + a.id() + "/read?page=");
        assertThat(graph.at("/nodes/1/id").asString()).isEqualTo(mid.toString());
        assertThat(graph.at("/nodes/1/otherBooks").asInt()).isEqualTo(0);
        assertThat(graph.path("edges")).hasSize(2);
        JsonNode prereq = graph.path("edges").valueStream().filter(e -> e.path("type").asString().equals("PREREQUISITE_OF"))
                .findFirst().orElseThrow();
        assertThat(prereq.path("source").asString()).isEqualTo(mid.toString());
        assertThat(prereq.path("target").asString()).isEqualTo(big.toString());
        assertThat(prereq.path("statedByOthers").asInt()).isEqualTo(1);
        assertThat(codes(graph)).doesNotContain("CONCEPTS_LIMITED");

        JsonNode limited = getJson("/api/books/" + a.id() + "/concept-graph?limit=2", 200);
        assertThat(limited.path("nodes")).hasSize(2);
        assertThat(limited.path("concepts").asInt()).isEqualTo(3);
        assertThat(codes(limited)).contains("CONCEPTS_LIMITED");
        // the part-of relation lies outside the two concepts shown
        assertThat(limited.path("edges")).hasSize(1);
        assertThat(limited.path("relations").asInt()).isEqualTo(2);
    }

    @Test
    void theConceptMapOfABookThatIsNotReadyOrMissing() throws Exception {
        Book hidden = book("Unfinished", "Author U", TEXT);
        UUID c = concept("hidden concept " + UUID.randomUUID());
        mention(c, hidden, 0, "DEFINES", "x");

        JsonNode graph = getJson("/api/books/" + hidden.id() + "/concept-graph", 200);
        assertThat(graph.path("ready").asBoolean()).isFalse();
        assertThat(graph.path("nodes")).isEmpty();
        assertThat(codes(graph)).containsExactly("BOOK_NOT_READY");
        assertThat(getJson("/api/books/" + UUID.randomUUID() + "/concept-graph", 404).path("code").asString())
                .isEqualTo("BOOK_NOT_FOUND");
        assertThat(getJson("/api/books/" + hidden.id() + "/concept-graph?limit=0", 400).path("code").asString())
                .isEqualTo("DISCOVERY_INPUT_INVALID");
    }

    @Test
    void aPartlyReadBookIsFlaggedOnItsConceptMap() throws Exception {
        Book partial = bookBy("Partly", List.of("Author P"), TEXT);
        ready(partial, 0, 3, 10);
        mention(concept("partly " + UUID.randomUUID()), partial, 0, "DEFINES", "x");

        JsonNode graph = getJson("/api/books/" + partial.id() + "/concept-graph", 200);
        assertThat(graph.path("partial").asBoolean()).isTrue();
        assertThat(codes(graph)).contains("BOOK_PARTLY_READ");
    }

    // ------------------------------------------------------------------------------------ concept neighbourhood

    @Test
    void theNeighbourhoodHasRelatedConceptsByTypeAndDirectionAndTheBooksThatSpeakOfIt() throws Exception {
        Book a = ready("Speaks");
        Book b = ready("Also speaks");
        Book hidden = book("Not ready", "Author H", TEXT);
        UUID center = concept("center " + UUID.randomUUID());
        UUID before = concept("before " + UUID.randomUUID());
        UUID after = concept("after " + UUID.randomUUID());
        UUID alt = concept("alternative " + UUID.randomUUID());
        UUID unseen = concept("unseen " + UUID.randomUUID());
        mention(center, a, 0, "EXPLAINS", "center explained");
        mention(center, a, 1, "DEFINES", "center defined");
        mention(center, b, 0, "APPLIES", "center applied");
        mention(center, hidden, 0, "DEFINES", "hidden");
        mention(before, a, 2, "MENTIONS", "before");
        prerequisite(before, center, a, 0);
        prerequisite(before, center, b, 0);
        prerequisite(center, after, a, 1);
        jdbc.update("""
                INSERT INTO concept_relation (id, from_concept_id, to_concept_id, type, book_id, evidence_chunk_id)
                VALUES (?, ?, ?, 'ALTERNATIVE_TO', ?, ?)""", UUID.randomUUID(), center, alt, a.id(), a.seeded().chunkIds().get(0));
        prerequisite(center, unseen, hidden, 0);

        JsonNode result = getJson("/api/concepts/" + center + "/neighbourhood", 200);

        assertThat(result.at("/concept/id").asString()).isEqualTo(center.toString());
        assertThat(result.at("/concept/books").asInt()).isEqualTo(2);
        assertThat(result.at("/concept/mentions").asInt()).isEqualTo(3);
        assertThat(result.path("relations")).hasSize(3);
        JsonNode first = result.at("/relations/0");
        assertThat(first.path("type").asString()).isEqualTo("PREREQUISITE_OF");
        assertThat(first.path("outgoing").asBoolean()).isFalse();
        assertThat(first.path("source").asString()).isEqualTo(before.toString());
        assertThat(first.path("target").asString()).isEqualTo(center.toString());
        assertThat(first.path("books").asInt()).isEqualTo(2);
        assertThat(first.path("statedBy")).hasSize(2);
        JsonNode outgoing = result.path("relations").valueStream().filter(r -> r.path("target").asString()
                .equals(after.toString())).findFirst().orElseThrow();
        assertThat(outgoing.path("outgoing").asBoolean()).isTrue();
        assertThat(outgoing.path("source").asString()).isEqualTo(center.toString());
        assertThat(ids(result.path("neighbours"))).containsExactlyInAnyOrder(before.toString(), after.toString(),
                alt.toString());
        // a relation only a book that is not ready states is not drawn
        assertThat(ids(result.path("neighbours"))).doesNotContain(unseen.toString());
        assertThat(result.path("neighbours").valueStream().filter(n -> n.path("id").asString().equals(before.toString()))
                .findFirst().orElseThrow().path("books").asInt()).isEqualTo(1);
        assertThat(result.path("books")).hasSize(2);
        assertThat(result.at("/books/0/book/id").asString()).isEqualTo(a.id().toString());
        assertThat(result.at("/books/0/mentions").asInt()).isEqualTo(2);
        assertThat(result.at("/books/0/kind").asString()).isEqualTo("DEFINES");
        assertThat(result.at("/books/0/place/readerPath").asString()).startsWith("/books/" + a.id() + "/read?page=");
        assertThat(result.path("booksTotal").asInt()).isEqualTo(2);
        assertThat(result.path("booksNotReady").asInt()).isEqualTo(1);
        assertThat(codes(result)).contains("BOOKS_NOT_READY");

        JsonNode typed = getJson("/api/concepts/" + center + "/neighbourhood?types=alternative_to", 200);
        assertThat(typed.path("relations")).hasSize(1);
        assertThat(typed.at("/relations/0/type").asString()).isEqualTo("ALTERNATIVE_TO");
    }

    @Test
    void theNeighbourhoodIsCappedAndSaysSo() throws Exception {
        Book a = ready("Many relations");
        UUID center = concept("hub " + UUID.randomUUID());
        mention(center, a, 0, "DEFINES", "hub");
        for (int i = 0; i < 5; i++) {
            UUID other = concept("neighbour " + i + " " + UUID.randomUUID());
            prerequisite(other, center, a, 0);
        }

        JsonNode capped = getJson("/api/concepts/" + center + "/neighbourhood?limit=2", 200);

        assertThat(capped.path("relations")).hasSize(2);
        assertThat(capped.path("relationsTotal").asInt()).isEqualTo(5);
        assertThat(codes(capped)).contains("RELATIONS_LIMITED");
        assertThat(getJson("/api/concepts/" + center + "/neighbourhood", 200).path("relations")).hasSize(5);
    }

    @Test
    void theNeighbourhoodRejectsUnknownConceptsAndBadInput() throws Exception {
        UUID lonely = concept("lonely " + UUID.randomUUID());

        assertThat(getJson("/api/concepts/" + UUID.randomUUID() + "/neighbourhood", 404).path("code").asString())
                .isEqualTo("CONCEPT_NOT_FOUND");
        assertThat(getJson("/api/concepts/" + lonely + "/neighbourhood?types=BOGUS", 400).path("code").asString())
                .isEqualTo("DISCOVERY_INPUT_INVALID");
        assertThat(getJson("/api/concepts/" + lonely + "/neighbourhood?limit=1000", 400).path("code").asString())
                .isEqualTo("DISCOVERY_INPUT_INVALID");
        JsonNode none = getJson("/api/concepts/" + lonely + "/neighbourhood", 200);
        assertThat(codes(none)).contains("NO_RELATIONS", "NO_READY_BOOK_SPEAKS_OF_IT");
    }

    /** B needs {@code count} prerequisites that A teaches. */
    private void buildsOn(Book b, Book a, int count) {
        for (int i = 0; i < count; i++) {
            UUID x = concept("prerequisite " + UUID.randomUUID());
            UUID y = concept("advanced " + UUID.randomUUID());
            mention(x, a, i % 4, "DEFINES", "A defines x");
            mention(y, b, i % 4, "EXPLAINS", "B explains y");
            prerequisite(x, y, a, i % 4);
        }
    }

    @Test
    void aMapOfACollectionHasEveryEdgeAmongItsBooksEvenWhenEachBookHasMoreStrongerPairsOutside() throws Exception {
        Book hub = ready("Hub");
        Book partner = ready("Partner");
        share(hub, partner, 3);
        // the hub shares more with 52 books outside than with its partner: the partner's pair is outside the hub's 50 strongest
        for (int i = 0; i < 52; i++) {
            Book outside = ready("Outside " + i);
            share(hub, outside, 6);
        }
        String collection = library.post("/api/collections", "{\"name\":\"Scope " + System.nanoTime()
                + "\",\"kind\":\"MANUAL\"}", 201).get("id").asString();
        library.put("/api/collections/" + collection + "/books/" + hub.id(), "{}", 200);
        library.put("/api/collections/" + collection + "/books/" + partner.id(), "{}", 200);

        JsonNode scoped = map("?kinds=SHARED_CONCEPTS&collectionId=" + collection);

        assertThat(scoped.path("edges")).hasSize(1);
        assertThat(scoped.at("/edges/0/evidence/shared").asInt()).isEqualTo(3);
        JsonNode whole = map("?kinds=SHARED_CONCEPTS&perBook=50");
        assertThat(edgeBetween(whole, hub, partner)).as("the whole map keeps the hub's 50 strongest pairs").isFalse();
    }

    private static boolean edgeBetween(JsonNode result, Book a, Book b) {
        for (JsonNode e : result.path("edges")) {
            String s = e.path("source").asString();
            String t = e.path("target").asString();
            if ((s.equals(a.id().toString()) && t.equals(b.id().toString()))
                    || (s.equals(b.id().toString()) && t.equals(a.id().toString()))) {
                return true;
            }
        }
        return false;
    }

    @Test
    void theDependenciesOfABookListItsBuildersEvenWhenBothBooksHaveFiftyStrongerPairs() throws Exception {
        Book x = ready("Middle");
        Book y = ready("Builder");
        buildsOn(y, x, 2);
        for (int i = 0; i < 50; i++) {
            Book foundation = ready("Foundation " + i);
            buildsOn(x, foundation, 3);
            buildsOn(y, foundation, 4);
        }

        JsonNode fromX = getJson("/api/books/" + x.id() + "/dependencies", 200);

        assertThat(layerOf(fromX, y)).as("the weaker builder is still found").isEqualTo(1);
        assertThat(edge(fromX, "BUILDS_ON", y, x)).isNotNull();
        assertThat(codes(fromX)).contains("DEPENDENCIES_LIMITED");
    }
}
