package com.personallibrary.discovery;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/** The chapters that speak of one concept, across books, in reading order, with honest notes for a sparse graph. */
class ConceptChaptersIT extends AbstractDiscoveryIT {

    private JsonNode chapters(UUID concept) throws Exception {
        return getJson("/api/concepts/" + concept + "/chapters");
    }

    @Test
    void sectionsAreGroupedByBookInReadingOrderWithAReaderLinkEach() throws Exception {
        Book a = readyBook("Alpha", "Ann Alpha", "Data types are explained first.", "Other things.", "Data types again, applied.");
        Book b = readyBook("Beta", "Bo Beta", "Types of data are defined here.");
        UUID type = concept("data type", "type of data");
        mention(type, a, 2, "APPLIES", "Applied in the third chapter");
        mention(type, a, 0, "DEFINES", "Defined in the first chapter");
        mention(type, a, 0, "MENTIONS", "Again in the first chapter");
        mention(type, b, 0, "DEFINES", "Defined by Beta");

        JsonNode result = chapters(type);

        assertThat(result.path("name").asString()).isEqualTo("data type");
        assertThat(result.path("aliases").get(0).asString()).isEqualTo("type of data");
        JsonNode books = result.path("books");
        assertThat(books).hasSize(2);
        assertThat(books.get(0).at("/book/id").asString()).isEqualTo(a.id().toString());
        assertThat(books.get(0).path("mentions").asInt()).isEqualTo(3);
        JsonNode chapters = books.get(0).path("chapters");
        assertThat(chapters).hasSize(2);
        assertThat(chapters.get(0).path("title").asString()).startsWith("Chapter 1");
        assertThat(chapters.get(0).path("mentions").asInt()).isEqualTo(2);
        assertThat(chapters.get(0).path("statement").asString()).isEqualTo("Defined in the first chapter");
        assertThat(chapters.get(0).path("kinds").get(0).asString()).isEqualTo("DEFINES");
        assertThat(chapters.get(1).path("title").asString()).startsWith("Chapter 3");
        for (JsonNode chapter : chapters) {
            assertThat(chapter.path("readerPath").asString()).startsWith("/books/" + a.id() + "/read?page=").contains("&hl=");
        }
        assertThat(books.get(1).at("/book/id").asString()).isEqualTo(b.id().toString());
        assertThat(codes(result)).doesNotContain("ONE_BOOK_ONLY");
    }

    @Test
    void oneBookOnlyIsSaidPlainly() throws Exception {
        Book a = readyBook("Alpha", "Ann Alpha", "Data types are explained.");
        readyBook("Beta", "Bo Beta", "Nothing here.");
        UUID type = concept("data type");
        mention(type, a, 0, "DEFINES", "Defined");

        JsonNode result = chapters(type);

        assertThat(result.path("books")).hasSize(1);
        assertThat(codes(result)).contains("ONE_BOOK_ONLY");
        assertThat(result.path("notes").get(0).path("message").asString()).contains("2 books ready for discovery");
    }

    @Test
    void booksThatAreNotReadyAreListedApartAndAPartlyReadBookSaysSo() throws Exception {
        Book a = book("Alpha", "Ann Alpha", "Data types are explained.");
        ready(a, 1, 0, 8);
        Book pending = book("Pending", "Pat Pending", "Data types too.");
        UUID type = concept("data type");
        mention(type, a, 0, "DEFINES", "Defined");
        mention(type, pending, 0, "DEFINES", "Defined too");

        JsonNode result = chapters(type);

        assertThat(result.path("books")).hasSize(1);
        assertThat(result.at("/books/0/book/partial").asBoolean()).isTrue();
        assertThat(result.at("/notReady/0/id").asString()).isEqualTo(pending.id().toString());
        assertThat(codes(result)).contains("BOOK_PARTLY_READ", "BOOKS_NOT_READY");
    }

    @Test
    void aConceptOfNoReadyBookSaysSoAndAnUnknownConceptIs404() throws Exception {
        Book pending = book("Pending", "Pat Pending", "Data types too.");
        UUID type = concept("data type");
        mention(type, pending, 0, "DEFINES", "Defined too");

        JsonNode result = chapters(type);

        assertThat(result.path("books")).isEmpty();
        assertThat(codes(result)).contains("NO_READY_BOOK_SPEAKS_OF_IT");
        assertThat(mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                .get("/api/concepts/" + UUID.randomUUID() + "/chapters")).andReturn().getResponse().getStatus())
                .isEqualTo(404);
    }

    @Test
    void theOverviewCountsTheConceptsTheReadyBooksShare() throws Exception {
        Book a = readyBook("Alpha", "Ann Alpha", "Data types.");
        Book b = readyBook("Beta", "Bo Beta", "Data types.");
        UUID shared = concept("data type");
        UUID single = concept("lonely concept");
        mention(shared, a, 0, "DEFINES", "x");
        mention(shared, b, 0, "DEFINES", "y");
        mention(single, a, 0, "MENTIONS", "z");

        JsonNode overview = getJson("/api/discovery/overview");

        assertThat(overview.path("concepts").asInt()).isEqualTo(2);
        assertThat(overview.path("sharedConcepts").asInt()).isEqualTo(1);
        assertThat(overview.path("readyBooks")).hasSize(2);
    }
}
