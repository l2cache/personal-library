package com.personallibrary.discovery;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/**
 * "How much do these two books share?": score, shares, topics and section pairs with a sample passage from each side;
 * honest when a book is not ready, when the books do not overlap and when an excerpt is not permitted.
 */
class OverlapViewIT extends AbstractDiscoveryIT {

    static final String SHARED_A = "Event sourcing stores every change as an event and rebuilds the state by replaying them.";
    static final String SHARED_B = "With event sourcing each change is kept as an event; the state is rebuilt by replay.";

    private String url(Book a, Book b) {
        return "/api/discovery/overlap?bookA=" + a.id() + "&bookB=" + b.id();
    }

    @Test
    void theOverlapNamesTheTopicsAndShowsOnePassageFromEachSide() throws Exception {
        Book a = readyBook("Ledgers", "Alice Author", SHARED_A, "Other things about tables.");
        Book b = readyBook("Streams", "Bob Writer", "Unrelated preface about gardens.", SHARED_B);
        UUID concept = concept("event sourcing");
        sectionOverlap(a, b, 0.4, 0, 1, "event sourcing", concept);

        JsonNode overlap = getJson(url(a, b), 200);

        assertThat(overlap.path("compared").asBoolean()).isTrue();
        assertThat(overlap.at("/a/id").asString()).isEqualTo(a.id().toString());
        assertThat(overlap.at("/b/id").asString()).isEqualTo(b.id().toString());
        assertThat(overlap.path("score").asDouble()).isEqualTo(0.4);
        assertThat(overlap.path("topics")).hasSize(1);
        assertThat(overlap.at("/topics/0/topic").asString()).isEqualTo("event sourcing");
        assertThat(overlap.at("/topics/0/conceptId").asString()).isEqualTo(concept.toString());
        JsonNode section = overlap.at("/sections/0");
        assertThat(section.path("level").asString()).isEqualTo("overlapping");
        assertThat(section.at("/a/readerPath").asString()).contains("/books/" + a.id() + "/read");
        assertThat(section.at("/b/readerPath").asString()).contains("/books/" + b.id() + "/read");
        JsonNode sample = section.at("/samples/0");
        assertThat(sample.at("/a/text").asString()).contains("replaying");
        assertThat(sample.at("/b/text").asString()).contains("rebuilt by replay");
        assertThat(sample.at("/a/readerPath").asString()).contains("/books/" + a.id() + "/read").contains("&hl=");
        assertThat(sample.at("/b/readerPath").asString()).contains("/books/" + b.id() + "/read");
    }

    @Test
    void seenFromTheOtherBookTheSidesAreSwapped() throws Exception {
        Book a = readyBook("Ledgers", "Alice Author", SHARED_A);
        Book b = readyBook("Streams", "Bob Writer", SHARED_B);
        sectionOverlap(a, b, 0.5, 0, 0, "event sourcing", null);

        JsonNode forward = getJson(url(a, b), 200);
        JsonNode backward = getJson(url(b, a), 200);

        assertThat(backward.at("/a/id").asString()).isEqualTo(b.id().toString());
        assertThat(backward.at("/sections/0/samples/0/a/text").asString())
                .isEqualTo(forward.at("/sections/0/samples/0/b/text").asString());
        assertThat(backward.at("/sections/0/a/readerPath").asString()).contains(b.id().toString());
        // each side's share belongs to its own book
        assertThat(backward.path("sharedA").asDouble()).isEqualTo(forward.path("sharedB").asDouble());
        assertThat(backward.path("sharedB").asDouble()).isEqualTo(forward.path("sharedA").asDouble());
    }

    @Test
    void booksThatWereComparedAndShareNothingSaySo() throws Exception {
        Book a = readyBook("Ledgers", "Alice Author", SHARED_A);
        Book b = readyBook("Gardens", "Bob Gardener", "Gardens need water and sunshine in the morning.");

        JsonNode overlap = getJson(url(a, b), 200);

        assertThat(overlap.path("compared").asBoolean()).isTrue();
        assertThat(overlap.path("score").asDouble()).isZero();
        assertThat(overlap.path("sections")).isEmpty();
        assertThat(codes(overlap)).containsExactly("NO_OVERLAP");
    }

    @Test
    void aBookThatIsNotReadyHasNoOverlapYetAndTheResultSaysItWasNotCompared() throws Exception {
        Book a = readyBook("Ledgers", "Alice Author", SHARED_A);
        Book b = book("Pending", "Bob Writer", SHARED_B);

        JsonNode overlap = getJson(url(a, b), 200);

        assertThat(overlap.path("compared").asBoolean()).isFalse();
        assertThat(overlap.path("score").isNull()).isTrue();
        assertThat(overlap.at("/b/ready").asBoolean()).isFalse();
        assertThat(codes(overlap)).containsExactly("BOOKS_NOT_READY");
        assertThat(overlap.path("notes").get(0).path("message").asString()).contains("Pending");
    }

    @Test
    void anExcerptTheBookDoesNotPermitIsNotShown() throws Exception {
        Book a = readyBook("Ledgers", "Alice Author", SHARED_A);
        Book b = readyBook("Streams", "Bob Writer", SHARED_B);
        sectionOverlap(a, b, 0.5, 0, 0, "event sourcing", null);
        jdbc.update("UPDATE book SET excerpt_policy = 'NONE' WHERE id = ?", b.id());

        JsonNode sample = getJson(url(a, b), 200).at("/sections/0/samples/0");

        assertThat(sample.at("/a/text").asString()).contains("replaying");
        assertThat(sample.at("/b/text").isNull()).isTrue();
        assertThat(sample.at("/b/readerPath").asString()).isNotBlank();
    }

    @Test
    void aBookReadOnlyInPartIsSaid() throws Exception {
        Book a = readyBook("Ledgers", "Alice Author", SHARED_A);
        Book b = readyBook("Streams", "Bob Writer", SHARED_B);
        ready(b, 2, 0, 10);

        assertThat(codes(getJson(url(a, b), 200))).contains("BOOK_PARTLY_READ");
    }

    @Test
    void theInputIsChecked() throws Exception {
        Book a = readyBook("Ledgers", "Alice Author", SHARED_A);

        getJson("/api/discovery/overlap?bookA=" + a.id() + "&bookB=" + a.id(), 400);
        getJson("/api/discovery/overlap?bookA=" + a.id() + "&bookB=" + UUID.randomUUID(), 404);
        getJson("/api/discovery/overlap?bookA=" + a.id(), 400);
    }
}
