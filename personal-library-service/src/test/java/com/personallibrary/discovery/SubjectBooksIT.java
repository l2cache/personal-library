package com.personallibrary.discovery;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/**
 * "Find a starting point": the ready books ranked for a subject with their best passages as citations, and an honest
 * result when the library is sparse, partly read or not ready.
 */
class SubjectBooksIT extends AbstractDiscoveryIT {

    static final String SUBJECT = "aggregate root consistency boundary";
    static final String ABOUT = "The aggregate root guards the consistency boundary of the aggregate and its invariants.";
    static final String ELSEWHERE = "Gardens need sunshine and water in the morning before the first frost arrives.";

    private JsonNode ask(String subject) throws Exception {
        return postJson("/api/discovery/subject-books", "{\"subject\": \"" + subject + "\"}");
    }

    @Test
    void booksAreRankedByTheirPassagesAndEachCarriesItsOwnCitations() throws Exception {
        Book strong = readyBook("Roots", "Dave Developer", ABOUT, "More on the aggregate root and its consistency"
                + " boundary: the root guards every invariant.");
        Book weak = readyBook("Gardens", "Bob Gardener", ELSEWHERE);
        UUID aggregate = concept("aggregate root");
        mention(aggregate, strong, 0, "DEFINES", "The root guards the boundary");
        mention(aggregate, strong, 1, "EXPLAINS", "Invariants are kept by the root");

        JsonNode run = ask(SUBJECT);

        assertThat(run.path("kind").asString()).isEqualTo("SUBJECT_BOOKS");
        JsonNode books = run.at("/subjectBooks/books");
        assertThat(books).hasSize(1);
        JsonNode first = books.get(0);
        assertThat(first.at("/book/id").asString()).isEqualTo(strong.id().toString());
        assertThat(first.path("rank").asInt()).isEqualTo(1);
        assertThat(first.path("score").asDouble()).isBetween(0.3, 1.0);
        assertThat(first.path("conceptMentions").asInt()).isEqualTo(2);
        assertThat(first.path("matchedConcepts").get(0).asString()).isEqualTo("aggregate root");
        assertThat(first.at("/places/0/readerPath").asString()).startsWith("/books/" + strong.id() + "/read?page=");
        // the citations are the book's passages, numbered in the run, and open in the reader
        assertThat(first.path("citations")).isNotEmpty();
        for (JsonNode ordinal : first.path("citations")) {
            JsonNode citation = run.path("citations").get(ordinal.asInt() - 1);
            assertThat(citation.path("ordinal").asInt()).isEqualTo(ordinal.asInt());
            assertThat(citation.path("bookId").asString()).isEqualTo(strong.id().toString());
            assertThat(citation.path("readerPath").asString()).contains("/read?page=").contains("citation=");
            assertThat(citation.path("messageId").isNull()).isTrue();
            assertThat(getJson("/api/citations/" + citation.path("id").asString()).path("bookId").asString())
                    .isEqualTo(strong.id().toString());
        }
        // the other ready book is named as one without evidence
        assertThat(run.at("/subjectBooks/withoutEvidence/0/id").asString()).isEqualTo(weak.id().toString());
        assertThat(codes(run)).contains("BOOKS_WITHOUT_EVIDENCE").doesNotContain("NOTHING_ON_SUBJECT");
        assertThat(run.at("/coverage/readyBooks").asInt()).isEqualTo(2);
        assertThat(run.at("/promptVersions").has("answer/passage-relevance")).isTrue();

        // the run can be read again, and is listed
        JsonNode again = getJson("/api/discovery/runs/" + run.path("id").asString());
        assertThat(again.at("/subjectBooks/books/0/book/id").asString()).isEqualTo(strong.id().toString());
        assertThat(again.path("citations")).hasSameSizeAs(run.path("citations"));
        assertThat(getJson("/api/discovery/runs").at("/runs/0/id").asString()).isEqualTo(run.path("id").asString());
    }

    @Test
    void aRunCanBeDeletedWithItsCitationsAndOnlyOnce() throws Exception {
        Book strong = readyBook("Roots", "Dave Developer", ABOUT, "More on the aggregate root and its consistency"
                + " boundary: the root guards every invariant.");
        UUID aggregate = concept("aggregate root");
        mention(aggregate, strong, 0, "DEFINES", "The root guards the boundary");
        JsonNode run = ask(SUBJECT);
        String id = run.path("id").asString();
        assertThat(run.path("citations")).isNotEmpty();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM citation WHERE discovery_run_id = ?::uuid", Integer.class, id))
                .isPositive();

        var delete = org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete("/api/discovery/runs/" + id);
        assertThat(mvc.perform(delete).andReturn().getResponse().getStatus()).isEqualTo(204);

        assertThat(jdbc.queryForObject("SELECT count(*) FROM citation WHERE discovery_run_id = ?::uuid", Integer.class, id))
                .isZero();
        var gone = mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/api/discovery/runs/" + id))
                .andReturn().getResponse();
        assertThat(gone.getStatus()).isEqualTo(404);
        assertThat(json.readTree(gone.getContentAsString()).path("code").asString()).isEqualTo("DISCOVERY_RUN_NOT_FOUND");
        assertThat(mvc.perform(delete).andReturn().getResponse().getStatus()).isEqualTo(404);
    }

    @Test
    void aBookThatOnlyTheGraphKnowsIsRankedWithoutPassages() throws Exception {
        Book graphOnly = readyBook("Terms", "Eve Editor", "Completely different words about nothing in common.");
        UUID concept = concept("consistency boundary");
        mention(concept, graphOnly, 0, "MENTIONS", "Mentioned in passing");

        JsonNode run = ask(SUBJECT);

        JsonNode first = run.at("/subjectBooks/books/0");
        assertThat(first.at("/book/id").asString()).isEqualTo(graphOnly.id().toString());
        assertThat(first.path("passages").asInt()).isZero();
        assertThat(first.path("citations")).isEmpty();
        assertThat(first.path("conceptMentions").asInt()).isEqualTo(1);
        assertThat(first.at("/places/0/readerPath").asString()).contains("/read?page=");
    }

    @Test
    void anEmptyAnswerSaysWhyWhenNothingBearsOnTheSubject() throws Exception {
        readyBook("Gardens", "Bob Gardener", ELSEWHERE);
        readyBook("Kitchen", "Cora Cook", "Bread needs flour and patience, and an oven that is hot enough.");

        JsonNode run = ask(SUBJECT);

        assertThat(run.at("/subjectBooks/books")).isEmpty();
        assertThat(run.at("/subjectBooks/withoutEvidence")).hasSize(2);
        assertThat(codes(run)).contains("NOTHING_ON_SUBJECT", "NO_CONCEPT_MATCH");
        assertThat(run.path("notes").toString()).contains("2 books ready for discovery");
    }

    @Test
    void booksThatAreNotReadyAreNotUsedAndAreNamed() throws Exception {
        Book ready = readyBook("Roots", "Dave Developer", ABOUT);
        Book pending = book("Pending", "Pat Pending", ABOUT);

        JsonNode run = ask(SUBJECT);

        assertThat(run.at("/subjectBooks/books")).hasSize(1);
        assertThat(run.at("/subjectBooks/books/0/book/id").asString()).isEqualTo(ready.id().toString());
        assertThat(run.at("/coverage/libraryBooks").asInt()).isEqualTo(2);
        assertThat(run.at("/coverage/notReadyCount").asInt()).isEqualTo(1);
        assertThat(run.at("/coverage/notReady/0/id").asString()).isEqualTo(pending.id().toString());
        assertThat(run.at("/coverage/notReady/0/reason").asString()).contains("not been worked out");
        assertThat(codes(run)).contains("BOOKS_NOT_READY");
        // the book that is not ready never appears in the citations
        run.path("citations").forEach(c -> assertThat(c.path("bookId").asString()).isNotEqualTo(pending.id().toString()));
    }

    @Test
    void aBookThatWasReadOnlyInPartSaysSo() throws Exception {
        Book partial = book("Partial", "Pia Partial", ABOUT);
        ready(partial, 2, 3, 12);

        JsonNode run = ask(SUBJECT);

        JsonNode book = run.at("/subjectBooks/books/0/book");
        assertThat(book.path("partial").asBoolean()).isTrue();
        assertThat(book.path("gaps").asInt()).isEqualTo(2);
        assertThat(book.path("skipped").asInt()).isEqualTo(3);
        assertThat(book.path("parts").asInt()).isEqualTo(12);
        assertThat(codes(run)).contains("BOOKS_PARTLY_READ", "BOOK_PARTLY_READ");
    }

    @Test
    void withoutAnyReadyBookTheResultExplainsWhy() throws Exception {
        book("Pending", "Pat Pending", ABOUT);

        JsonNode run = ask(SUBJECT);

        assertThat(run.at("/subjectBooks/books")).isEmpty();
        assertThat(codes(run)).contains("NO_READY_BOOKS");
        assertThat(run.at("/coverage/readyBooks").asInt()).isZero();
        assertThat(getJson("/api/discovery/overview").at("/coverage/libraryBooks").asInt()).isEqualTo(1);
    }

    @Test
    void theLimitBoundsTheRankingAndBadInputIsRejected() throws Exception {
        for (int i = 0; i < 3; i++) {
            readyBook("Roots " + i, "Author " + i, ABOUT);
        }

        JsonNode run = postJson("/api/discovery/subject-books", "{\"subject\": \"" + SUBJECT + "\", \"limit\": 2}");

        assertThat(run.at("/subjectBooks/books")).hasSize(2);
        assertThat(codes(run)).contains("MORE_BOOKS_THAN_SHOWN");
        assertThat(postStatus("/api/discovery/subject-books", "{\"subject\": \"  \"}")).isEqualTo(400);
        assertThat(postStatus("/api/discovery/subject-books", "{\"subject\": \"x\", \"limit\": 99}")).isEqualTo(400);
        assertThat(mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                .get("/api/discovery/runs/" + UUID.randomUUID())).andReturn().getResponse().getStatus()).isEqualTo(404);
    }
}
