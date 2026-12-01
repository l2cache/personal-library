package com.personallibrary.discovery;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/**
 * "What do I need first?": prerequisites from the graph's PREREQUISITE_OF relations of the ready books, explained from the
 * passages the relations rest on, checked, and an honest result when the graph says nothing.
 */
class PrerequisitesIT extends AbstractDiscoveryIT {

    private JsonNode ask(String topic) throws Exception {
        return postJson("/api/discovery/prerequisites", "{\"topic\": \"" + topic + "\"}");
    }

    /** Roots (the topic), Events (needed for it, stated by one book) and Ledgers (needed for Events, stated by another). */
    private Book[] chain() throws Exception {
        Book roots = readyBook("Roots", "Dave Developer",
                "The aggregate root guards the consistency boundary. It rests on domain events that are recorded first.",
                "A root is explained here at length with its invariants and its boundary.");
        Book events = readyBook("Events", "Eve Eventful",
                "Domain events are facts that happened. They are stored in an append only ledger of events.",
                "Events are defined here as immutable facts about the past of an aggregate.");
        Book ledgers = readyBook("Ledgers", "Lena Ledger", "An append only ledger records entries and never changes them.");
        UUID root = concept("aggregate root");
        UUID event = concept("domain events");
        UUID ledger = concept("append only ledger");
        mention(root, roots, 1, "DEFINES", "The root guards its boundary");
        mention(event, events, 1, "DEFINES", "Events are immutable facts");
        mention(ledger, ledgers, 0, "EXPLAINS", "A ledger records entries");
        prerequisite(event, root, roots, 0);
        prerequisite(ledger, event, events, 0);
        return new Book[] {roots, events, ledgers};
    }

    @Test
    void prerequisitesAreTheGraphsWithAnExplanationCitingItsOwnPassages() throws Exception {
        Book[] books = chain();

        JsonNode run = ask("aggregate root");

        JsonNode result = run.path("prerequisites");
        assertThat(result.at("/targets/0/name").asString()).isEqualTo("aggregate root");
        JsonNode steps = result.path("steps");
        assertThat(steps).hasSize(2);
        assertThat(steps.get(0).path("concept").asString()).isEqualTo("domain events");
        assertThat(steps.get(0).path("depth").asInt()).isEqualTo(1);
        assertThat(steps.get(0).path("requiredFor").asString()).isEqualTo("aggregate root");
        assertThat(steps.get(0).at("/statedBy/0/id").asString()).isEqualTo(books[0].id().toString());
        assertThat(steps.get(1).path("concept").asString()).isEqualTo("append only ledger");
        assertThat(steps.get(1).path("depth").asInt()).isEqualTo(2);
        assertThat(steps.get(1).path("requiredFor").asString()).isEqualTo("domain events");
        assertThat(steps.get(1).at("/statedBy/0/id").asString()).isEqualTo(books[1].id().toString());
        // each prerequisite says where to read it
        assertThat(steps.get(0).at("/readIn/0/book/id").asString()).isEqualTo(books[1].id().toString());
        assertThat(steps.get(0).at("/readIn/0/readerPath").asString()).contains("/read?page=");
        assertThat(result.at("/targetPlaces/0/book/id").asString()).isEqualTo(books[0].id().toString());

        assertThat(result.path("synthesis").asString()).isEqualTo("DONE");
        for (JsonNode step : steps) {
            assertThat(step.path("explanation").asString()).contains(step.path("concept").asString());
            assertThat(step.path("support").asString()).isEqualTo("SUPPORTED");
            assertThat(step.path("citations")).isNotEmpty();
            for (JsonNode ordinal : step.path("citations")) {
                JsonNode citation = run.path("citations").get(ordinal.asInt() - 1);
                // the passage of a prerequisite is one of the books that state it or define it
                assertThat(citation.path("claim").asString()).isEqualTo(step.path("explanation").asString());
                assertThat(citation.path("bookId").asString()).isIn(books[0].id().toString(), books[1].id().toString(),
                        books[2].id().toString());
            }
        }
        assertThat(result.path("overview").asString()).isNotBlank();
        assertThat(result.path("overviewSupport").asString()).isEqualTo("SUPPORTED");
        assertThat(result.path("overviewStatus").asString()).isEqualTo("WRITTEN");
        assertThat(run.path("promptVersions").has("discovery/prerequisites")).isTrue();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM llm_call WHERE trace_id = ?::uuid AND purpose = ?",
                Integer.class, run.path("traceId").asString(), "DISCOVERY_PREREQUISITES")).isPositive();
    }

    @Test
    void aSinglePrerequisiteHasNoOverviewAndTheResultSaysWhy() throws Exception {
        Book roots = readyBook("Roots", "Dave Developer", "The aggregate root rests on domain events that are recorded first.");
        UUID root = concept("aggregate root");
        UUID event = concept("domain events");
        mention(root, roots, 0, "DEFINES", "The root guards its boundary");
        mention(event, roots, 0, "EXPLAINS", "Events are recorded first");
        prerequisite(event, root, roots, 0);

        JsonNode result = ask("aggregate root").path("prerequisites");

        assertThat(result.path("steps")).hasSize(1);
        assertThat(result.path("steps").get(0).path("support").asString()).isEqualTo("SUPPORTED");
        assertThat(result.path("synthesis").asString()).isEqualTo("DONE");
        assertThat(result.path("overview").isNull()).isTrue();
        assertThat(result.path("overviewStatus").asString()).isEqualTo("NOT_NEEDED");
    }

    @Test
    void anOrderIsNotAskedForWhenOnlyOneStepHasPassagesToExplainIt() throws Exception {
        Book roots = readyBook("Roots", "Dave Developer", "The aggregate root rests on domain events that are recorded first.");
        UUID root = concept("aggregate root");
        UUID event = concept("domain events");
        UUID ledger = concept("append only ledger");
        mention(root, roots, 0, "DEFINES", "The root guards its boundary");
        mention(event, roots, 0, "EXPLAINS", "Events are recorded first");
        prerequisite(event, root, roots, 0);
        // the second prerequisite rests on a chunk that is not in the book any more and nothing defines it
        jdbc.update("""
                INSERT INTO concept_relation (id, from_concept_id, to_concept_id, type, book_id, evidence_chunk_id)
                VALUES (?, ?, ?, 'PREREQUISITE_OF', ?, ?)""", UUID.randomUUID(), ledger, root, roots.id(), UUID.randomUUID());

        JsonNode result = ask("aggregate root").path("prerequisites");

        assertThat(result.path("steps")).hasSize(2);
        assertThat(result.path("synthesis").asString()).isEqualTo("DONE");
        assertThat(result.path("overview").isNull()).isTrue();
        assertThat(result.path("overviewStatus").asString()).isEqualTo("NOT_SUPPORTED");
    }

    @Test
    void anExplanationThePassagesDoNotSupportStaysVisibleAndMarked() throws Exception {
        chain();

        JsonNode run = ask("aggregate root UNSUPPORTED");

        // "aggregate root UNSUPPORTED" still matches the concept by name
        JsonNode steps = run.at("/prerequisites/steps");
        assertThat(steps.get(0).path("support").asString()).isEqualTo("UNSUPPORTED");
        assertThat(steps.get(0).path("explanation").asString()).contains("UNSUPPORTED");
        assertThat(steps.get(1).path("support").asString()).isEqualTo("SUPPORTED");
        assertThat(codes(run)).contains("STATEMENTS_NOT_SUPPORTED");
    }

    @Test
    void aLabelOfAnotherPassageIsDroppedFromTheExplanation() throws Exception {
        chain();

        JsonNode run = ask("aggregate root FOREIGNLABEL");

        JsonNode first = run.at("/prerequisites/steps/0");
        assertThat(first.path("citations")).hasSize(1);
        assertThat(first.path("support").asString()).isEqualTo("SUPPORTED");
    }

    @Test
    void whenTheBooksStateNoPrerequisiteTheResultSaysSoAndShowsWhereTheTopicIsExplained() throws Exception {
        Book roots = readyBook("Roots", "Dave Developer", "The aggregate root guards the consistency boundary.");
        readyBook("Gardens", "Bob Gardener", "Gardens need water.");
        mention(concept("aggregate root"), roots, 0, "DEFINES", "The root guards its boundary");

        JsonNode run = ask("aggregate root");

        assertThat(run.at("/prerequisites/steps")).isEmpty();
        assertThat(run.at("/prerequisites/synthesis").asString()).isEqualTo("NONE");
        assertThat(run.at("/prerequisites/targetPlaces/0/book/id").asString()).isEqualTo(roots.id().toString());
        assertThat(codes(run)).contains("NO_PREREQUISITE_RELATIONS");
        assertThat(run.path("citations")).isEmpty();
        assertThat(run.path("promptVersions")).isEmpty();
    }

    @Test
    void aTopicWithoutAConceptSaysSoAndPointsToTheSearch() throws Exception {
        Book roots = readyBook("Roots", "Dave Developer", "The aggregate root guards the consistency boundary.");
        mention(concept("aggregate root"), roots, 0, "DEFINES", "The root guards its boundary");

        JsonNode run = ask("quantum gravity");

        assertThat(run.at("/prerequisites/targets")).isEmpty();
        assertThat(codes(run)).contains("NO_CONCEPT_MATCH");
        assertThat(run.path("notes").toString()).contains("Find a starting point");
    }

    @Test
    void relationsOfBooksThatAreNotReadyAreNotUsed() throws Exception {
        Book roots = readyBook("Roots", "Dave Developer", "The aggregate root guards the consistency boundary.");
        Book pending = book("Pending", "Pat Pending", "Domain events are facts that happened.");
        UUID root = concept("aggregate root");
        UUID event = concept("domain events");
        mention(root, roots, 0, "DEFINES", "The root guards its boundary");
        mention(event, pending, 0, "DEFINES", "Events are facts");
        prerequisite(event, root, pending, 0);

        JsonNode run = ask("aggregate root");

        assertThat(run.at("/prerequisites/steps")).isEmpty();
        assertThat(codes(run)).contains("NO_PREREQUISITE_RELATIONS", "BOOKS_NOT_READY");
    }

    @Test
    void aFailedSynthesisKeepsTheGraphsPrerequisitesAndSaysWhy() throws Exception {
        chain();

        JsonNode run = ask("aggregate root GENFAIL");

        assertThat(run.at("/prerequisites/steps")).hasSize(2);
        assertThat(run.at("/prerequisites/synthesis").asString()).isEqualTo("UNAVAILABLE");
        assertThat(run.at("/prerequisites/synthesisProblem").asString()).contains("MODEL_REQUEST_REJECTED");
        assertThat(run.at("/prerequisites/steps/0/explanation").isNull()).isTrue();
        assertThat(run.at("/prerequisites/steps/0/support").asString()).isEqualTo("NONE");
        assertThat(codes(run)).contains("SYNTHESIS_UNAVAILABLE");
    }

    @Test
    void anAnswerThatIsNeverValidJsonIsReportedNotInvented() throws Exception {
        chain();

        JsonNode run = ask("aggregate root BADJSON");

        assertThat(run.at("/prerequisites/synthesis").asString()).isEqualTo("UNAVAILABLE");
        assertThat(run.at("/prerequisites/steps")).hasSize(2);
        assertThat(run.at("/prerequisites/overview").isNull()).isTrue();
    }

    @Test
    void aModelThatIsNotInTheCatalogIsRejected() throws Exception {
        chain();

        assertThat(postStatus("/api/discovery/prerequisites",
                "{\"topic\": \"aggregate root\", \"model\": {\"vendor\": \"nobody\", \"model\": \"nothing\"}}"))
                .isEqualTo(400);
        assertThat(postStatus("/api/discovery/prerequisites", "{\"topic\": \"\"}")).isEqualTo(400);
    }
}
