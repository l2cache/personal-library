package com.personallibrary.discovery;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/**
 * "Which books go with this one?": overlap, shared concepts, references, the same author and the same category, each with
 * its reason; before discovery readiness only author and category.
 */
class RelatedBooksIT extends AbstractDiscoveryIT {

    private JsonNode related(Book book) throws Exception {
        return getJson("/api/books/" + book.id() + "/related", 200);
    }

    private static JsonNode of(JsonNode result, Book other) {
        for (JsonNode r : result.path("related")) {
            if (r.path("id").asString().equals(other.id().toString())) {
                return r;
            }
        }
        return null;
    }

    private static String kinds(JsonNode related) {
        StringBuilder kinds = new StringBuilder();
        related.path("reasons").forEach(r -> kinds.append(r.path("kind").asString()).append(' '));
        return kinds.toString();
    }

    @Test
    void everyKindOfRelationComesWithItsReason() throws Exception {
        Book self = readyBook("Self", "Alice Author", "Event sourcing stores changes as events.");
        Book overlapping = readyBook("Overlapping", "Bob Writer", "Event sourcing keeps events.");
        Book sharing = readyBook("Sharing", "Carl Writer", "Events are facts.");
        Book cited = readyBook("Cited", "Dora Writer", "A cited book.");
        Book citing = readyBook("Citing", "Eve Writer", "A citing book.");
        Book sameAuthor = readyBook("Sibling", "Alice Author", "Something else entirely.");
        Book sameCategory = readyBook("Neighbour", "Fred Writer", "Something else entirely.");
        Book stranger = readyBook("Stranger", "Gina Writer", "Gardens need water and sunshine.");
        sectionOverlap(self, overlapping, 0.4, 0, 0, "event sourcing", null);
        UUID events = concept("domain events");
        mention(events, self, 0, "EXPLAINS", "Events are facts");
        mention(events, sharing, 0, "EXPLAINS", "Events are facts too");
        jdbc.update("""
                INSERT INTO work_reference (id, citing_book_id, normalized_key, title, raw_text, resolution, resolved_book_id)
                VALUES (gen_random_uuid(), ?, 'cited', 'Cited', 'Cited', 'RESOLVED', ?)""", self.id(), cited.id());
        jdbc.update("""
                INSERT INTO work_reference (id, citing_book_id, normalized_key, title, raw_text, resolution, resolved_book_id)
                VALUES (gen_random_uuid(), ?, 'self', 'Self', 'Self', 'RESOLVED', ?)""", citing.id(), self.id());
        category("Software design", self, sameCategory);

        JsonNode result = related(self);

        assertThat(result.path("discoveryReady").asBoolean()).isTrue();
        assertThat(kinds(of(result, overlapping))).contains("OVERLAP");
        assertThat(of(result, overlapping).at("/reasons/0/text").asString()).contains("overlap");
        assertThat(kinds(of(result, sharing))).contains("SHARED_CONCEPTS");
        assertThat(of(result, sharing).at("/reasons/0/text").asString()).contains("domain events");
        assertThat(kinds(of(result, cited))).contains("REFERS_TO");
        assertThat(kinds(of(result, citing))).contains("REFERRED_BY");
        assertThat(kinds(of(result, sameAuthor))).contains("SAME_AUTHOR");
        assertThat(of(result, sameAuthor).at("/reasons/0/text").asString()).contains("Alice Author");
        assertThat(kinds(of(result, sameCategory))).contains("SAME_CATEGORY");
        assertThat(of(result, sameCategory).at("/reasons/0/text").asString()).contains("Software design");
        assertThat(of(result, stranger)).isNull();
        // the stronger the relation the earlier: a reference and an overlap before an author in common, a category last
        assertThat(of(result, overlapping).path("score").asDouble()).isGreaterThan(of(result, sameAuthor).path("score").asDouble());
        assertThat(of(result, sameAuthor).path("score").asDouble()).isGreaterThan(of(result, sameCategory).path("score").asDouble());
        assertThat(result.at("/related/0/id").asString()).isIn(overlapping.id().toString(), cited.id().toString(),
                citing.id().toString());
        assertThat(of(result, self)).isNull();
    }

    @Test
    void beforeDiscoveryReadinessOnlyAuthorAndCategoryRelateBooks() throws Exception {
        Book self = book("Self", "Alice Author", "Event sourcing stores changes as events.");
        Book sibling = book("Sibling", "Alice Author", "Something else.");
        Book neighbour = readyBook("Neighbour", "Fred Writer", "Events are facts.");
        Book sharing = readyBook("Sharing", "Carl Writer", "Events are facts.");
        UUID events = concept("domain events");
        mention(events, self, 0, "EXPLAINS", "Events are facts");
        mention(events, sharing, 0, "EXPLAINS", "Events are facts too");
        category("Software design", self, neighbour);

        JsonNode result = related(self);

        assertThat(result.path("discoveryReady").asBoolean()).isFalse();
        assertThat(codes(result)).contains("BOOK_NOT_READY");
        assertThat(kinds(of(result, sibling))).isEqualTo("SAME_AUTHOR ");
        assertThat(kinds(of(result, neighbour))).isEqualTo("SAME_CATEGORY ");
        assertThat(of(result, sharing)).isNull();
        assertThat(of(result, neighbour).path("ready").asBoolean()).isTrue();
        assertThat(of(result, sibling).path("ready").asBoolean()).isFalse();
    }

    @Test
    void aBookWithNothingInCommonSaysSo() throws Exception {
        Book self = readyBook("Self", "Alice Author", "Event sourcing stores changes as events.");
        readyBook("Stranger", "Gina Writer", "Gardens need water and sunshine.");

        JsonNode result = related(self);

        assertThat(result.path("related")).isEmpty();
        assertThat(codes(result)).contains("NOTHING_RELATED");
    }

    @Test
    void referencesOfABookThatIsNotReadyAreNotUsed() throws Exception {
        Book self = readyBook("Self", "Alice Author", "Event sourcing stores changes as events.");
        Book pending = book("Pending", "Bob Writer", "A book still being worked out.");
        Book cited = book("Cited", "Carl Writer", "Another book still being worked out.");
        jdbc.update("""
                INSERT INTO work_reference (id, citing_book_id, normalized_key, title, raw_text, resolution, resolved_book_id)
                VALUES (gen_random_uuid(), ?, 'self', 'Self', 'Self', 'RESOLVED', ?)""", pending.id(), self.id());
        jdbc.update("""
                INSERT INTO work_reference (id, citing_book_id, normalized_key, title, raw_text, resolution, resolved_book_id)
                VALUES (gen_random_uuid(), ?, 'cited', 'Cited', 'Cited', 'RESOLVED', ?)""", self.id(), cited.id());

        JsonNode result = related(self);

        assertThat(of(result, pending)).isNull();
        assertThat(of(result, cited)).isNull();
        assertThat(codes(result)).contains("NOTHING_RELATED");
    }

    @Test
    void theListIsLimitedAndTheInputChecked() throws Exception {
        Book self = readyBook("Self", "Alice Author", "Event sourcing stores changes as events.");
        readyBook("One", "Alice Author", "One.");
        readyBook("Two", "Alice Author", "Two.");

        JsonNode result = getJson("/api/books/" + self.id() + "/related?limit=1", 200);

        assertThat(result.path("related")).hasSize(1);
        assertThat(codes(result)).contains("RELATED_LIMITED");
        getJson("/api/books/" + self.id() + "/related?limit=0", 400);
        getJson("/api/books/" + UUID.randomUUID() + "/related", 404);
    }
}
