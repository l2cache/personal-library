package com.personallibrary.knowledge.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.UUID;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/**
 * What the knowledge stages do when the model gives no answer, as against an answer of "no" or "not sure": a call that
 * failed or was refused is not remembered, the stage ends degraded (so the engine runs it again) and the next run asks
 * again; what a deleted book leaves behind is cleaned up; the read API refuses a book that does not exist.
 */
class KnowledgeFailuresIT extends AbstractKnowledgeIT {

    private static String mention(String title, String author) {
        return " and now see \"" + title + "\" by " + author + " (2003). ";
    }

    private JsonNode getJson(String path) throws Exception {
        return json.readTree(mvc.perform(get(path)).andReturn().getResponse().getContentAsString());
    }

    private String degradedReason(UUID book, String stage) {
        return jdbc.queryForObject("SELECT degraded_reason FROM processing_job WHERE book_id = ? AND stage = ?",
                String.class, book, stage);
    }

    /** The engine's backoff is a wait in real time: the test asks for the retry at once. */
    private void retryNow(UUID book) {
        jdbc.update("UPDATE processing_job SET run_after = now() WHERE book_id = ? AND status = 'PENDING'", book);
    }

    @Test
    void aPartWhoseModelCallFailedMakesTheStageDegradedAndTheRetryAsksOnlyForIt() throws Exception {
        UUID book = book("Rejected Book " + System.nanoTime(), null, chapter("Rejected chapter",
                prose(12_000, "aggregates"), prose(12_000, "repositories")));
        knowledge.reject = true;

        engine.runUntilIdle();

        assertThat(stageStatus(book, "EXTRACT_KNOWLEDGE")).as("run again by the engine").isEqualTo("PENDING");
        assertThat(degradedReason(book, "EXTRACT_KNOWLEDGE")).contains("2 parts could not be read because the model"
                + " call failed");
        assertThat(jdbc.queryForObject("SELECT reason FROM knowledge_extraction WHERE book_id = ? AND status = 'GAP'"
                + " LIMIT 1", String.class, book)).startsWith("The model call failed");
        int asked = knowledge.extractRequests.get();
        assertThat(asked).as("two attempts for each part").isEqualTo(4);

        knowledge.reject = false;
        retryNow(book);
        engine.runUntilIdle();

        assertThat(stageStatus(book, "EXTRACT_KNOWLEDGE")).isEqualTo("DONE");
        assertThat(degradedReason(book, "EXTRACT_KNOWLEDGE")).isNull();
        assertThat(knowledge.extractRequests.get() - asked).as("the two gaps").isEqualTo(2);
        assertThat(count("SELECT count(*) FROM knowledge_extraction WHERE book_id = ? AND status = 'GAP'", book))
                .isZero();
        assertThat(stageStatus(book, "OVERLAP")).isEqualTo("DONE");
    }

    @Test
    void anAnswerTheModelGaveThatIsNotUsableStaysAGapAndTheBookIsReadyWithAPartialMark() throws Exception {
        UUID book = book("Partial Book " + System.nanoTime(), null, chapter("Partial chapter",
                prose(12_000, "aggregates"), prose(12_000, "repositories")));
        knowledge.invalidFor = "Partial chapter";

        engine.runUntilIdle();

        assertThat(stageStatus(book, "EXTRACT_KNOWLEDGE")).isEqualTo("DONE");
        assertThat(degradedReason(book, "EXTRACT_KNOWLEDGE")).as("a final gap, not a failed call").isNull();
        JsonNode view = getJson("/api/books/" + book + "/knowledge");
        assertThat(view.at("/readiness/ready").asBoolean()).isTrue();
        assertThat(view.at("/readiness/partial").asBoolean()).isTrue();
        assertThat(view.at("/readiness/gaps").asInt()).isEqualTo(2);
        assertThat(getJson("/api/books/" + book).at("/discoveryGaps").asInt()).isEqualTo(2);

        knowledge.reset();
        start(book);
        engine.runUntilIdle();

        assertThat(getJson("/api/books/" + book + "/knowledge").at("/readiness/partial").asBoolean()).isFalse();
        assertThat(getJson("/api/books/" + book).at("/discoveryGaps").asInt()).isZero();
    }

    @Test
    void aRefusedMergeIsNotRememberedAndTheStageIsDegradedUntilTheModelAnswers() throws Exception {
        String suffix = Long.toString(System.nanoTime());
        book("Refused First " + suffix, null, chapter("Builders", prose(900, "builders")));
        engine.runUntilIdle();
        knowledge.sameAs.put("constructors", "Builders");
        knowledge.refuse = true;
        UUID second = book("Refused Second " + suffix, null, chapter("Constructors", prose(900, "constructors")));

        engine.runUntilIdle();

        assertThat(stageStatus(second, "LINK_KNOWLEDGE")).isEqualTo("PENDING");
        assertThat(degradedReason(second, "LINK_KNOWLEDGE")).contains("no usable answer");
        assertThat(count("SELECT count(*) FROM book_concept_link WHERE book_id = ? AND normalized_name ="
                + " 'constructors'", second)).as("nothing is remembered").isZero();
        assertThat(count("SELECT count(*) FROM concept WHERE normalized_name = 'constructors'")).isZero();

        knowledge.refuse = false;
        retryNow(second);
        engine.runUntilIdle();

        assertThat(stageStatus(second, "LINK_KNOWLEDGE")).isEqualTo("DONE");
        assertThat(degradedReason(second, "LINK_KNOWLEDGE")).isNull();
        assertThat(jdbc.queryForObject("SELECT how FROM book_concept_link WHERE book_id = ? AND normalized_name ="
                + " 'constructors'", String.class, second)).isEqualTo("MERGED");
    }

    @Test
    void aRefusedReferenceDecisionKeepsTheReferenceOpenAndIsAskedAgain() throws Exception {
        String suffix = Long.toString(System.nanoTime());
        String owned = "Refusal Garden Compendium " + suffix;
        UUID a = book(owned, null, chapter("Soil", prose(900, "gardening")));
        engine.runUntilIdle();
        knowledge.refuse = true;
        UUID citing = book("Refusal Citing " + suffix, null, chapter("First", prose(900, "reading")
                + mention(owned, "Test Author")));

        engine.runUntilIdle();

        assertThat(degradedReason(citing, "LINK_KNOWLEDGE")).contains("no usable answer");
        assertThat(jdbc.queryForObject("SELECT resolution FROM work_reference WHERE citing_book_id = ?", String.class,
                citing)).isEqualTo("UNDECIDED");
        assertThat(jdbc.queryForObject("SELECT candidates_hash FROM work_reference WHERE citing_book_id = ?",
                String.class, citing)).as("not remembered").isNull();

        knowledge.refuse = false;
        retryNow(citing);
        engine.runUntilIdle();

        assertThat(jdbc.queryForObject("SELECT resolved_book_id FROM work_reference WHERE citing_book_id = ?",
                UUID.class, citing)).isEqualTo(a);
        assertThat(degradedReason(citing, "LINK_KNOWLEDGE")).isNull();
    }

    @Test
    void aRefusedOverlapDecisionIsNotRememberedAndThePairIsAskedAgain() throws Exception {
        String suffix = Long.toString(System.nanoTime());
        String shared = prose(900, "aggregates");
        book("Refused Overlap A " + suffix, null, chapter("Shared Ground", shared));
        engine.runUntilIdle();
        knowledge.refuse = true;
        UUID b = book("Refused Overlap B " + suffix, null, chapter("Common Core", shared));

        engine.runUntilIdle();

        assertThat(degradedReason(b, "OVERLAP")).contains("could not be decided");
        assertThat(count("SELECT count(*) FROM overlap_check")).as("a refusal is not an answer").isZero();
        assertThat(count("SELECT count(*) FROM section_overlap")).isZero();

        knowledge.reset();
        retryNow(b);
        engine.runUntilIdle();

        assertThat(degradedReason(b, "OVERLAP")).isNull();
        assertThat(count("SELECT count(*) FROM section_overlap")).isEqualTo(1);
        assertThat(stageSummary(b, "OVERLAP")).containsPattern("\\d+ ms");
    }

    @Test
    void whenTheBookAReferenceWasResolvedToIsDeletedTheReferenceIsOpenAgainAndItsOverlapsGo() throws Exception {
        String suffix = Long.toString(System.nanoTime());
        String owned = "Deleted Garden Compendium " + suffix;
        String shared = prose(900, "aggregates");
        UUID a = book(owned, null, chapter("Shared Ground", shared));
        engine.runUntilIdle();
        UUID citing = book("Deleted Citing " + suffix, null, chapter("Common Core", shared + mention(owned,
                "Test Author")));
        engine.runUntilIdle();
        assertThat(jdbc.queryForObject("SELECT resolved_book_id FROM work_reference WHERE citing_book_id = ?",
                UUID.class, citing)).isEqualTo(a);
        assertThat(getJson("/api/books/" + citing + "/overlaps").at("/overlaps").size()).isEqualTo(1);

        jdbc.update("DELETE FROM book WHERE id = ?", a);

        assertThat(jdbc.queryForObject("SELECT resolution FROM work_reference WHERE citing_book_id = ?", String.class,
                citing)).isEqualTo("UNDECIDED");
        assertThat(jdbc.queryForObject("SELECT candidates_hash FROM work_reference WHERE citing_book_id = ?",
                String.class, citing)).isNull();
        assertThat(getJson("/api/books/" + citing + "/references").at("/references/0/resolvedBook").isNull()
                || getJson("/api/books/" + citing + "/references").at("/references/0/resolvedBook").isMissingNode())
                .isTrue();
        assertThat(getJson("/api/books/" + citing + "/overlaps").at("/overlaps").size()).isZero();
        assertThat(count("SELECT count(*) FROM book_discovery_readiness WHERE book_id = ?", a)).isZero();
        assertThat(count("SELECT count(*) FROM book_card WHERE book_id = ?", a)).isZero();
    }

    @Test
    void twoBooksLinkedAtTheSameTimeMakeOneConceptOfTheNameTheyShare() throws Exception {
        String suffix = Long.toString(System.nanoTime());
        UUID a = book("Concurrent A " + suffix, null, chapter("One", prose(900, "turbines")));
        UUID b = book("Concurrent B " + suffix, null, chapter("Two", prose(900, "turbines")));

        engine.runUntilIdle();

        assertThat(stageStatus(a, "LINK_KNOWLEDGE")).isEqualTo("DONE");
        assertThat(stageStatus(b, "LINK_KNOWLEDGE")).isEqualTo("DONE");
        assertThat(count("SELECT count(*) FROM concept WHERE normalized_name = 'turbines'")).isEqualTo(1);
        assertThat(count("SELECT count(DISTINCT book_id) FROM concept_mention m JOIN concept c ON c.id ="
                + " m.concept_id WHERE c.normalized_name = 'turbines'")).isEqualTo(2);
        assertThat(count("SELECT count(*) FROM book_discovery_readiness WHERE book_id IN (?, ?)", a, b)).isEqualTo(2);
    }

    @Test
    void aSpanOfAnOverlapIsHighlightedOnlyOnTheTextItWasComputedOn() throws Exception {
        String suffix = Long.toString(System.nanoTime());
        String shared = prose(900, "aggregates");
        UUID a = book("Span A " + suffix, null, chapter("Shared Ground", shared));
        engine.runUntilIdle();
        UUID b = book("Span B " + suffix, null, chapter("Common Core", shared));
        engine.runUntilIdle();
        JsonNode before = getJson("/api/books/" + b + "/overlaps");
        assertThat(before.at("/overlaps/0/sections/0/mine/readerPath").asString()).contains("&hl=");
        assertThat(before.at("/overlaps/0/sections/0/theirs/readerPath").asString()).contains("&hl=");

        // book a's text is cut again: its side of the pair no longer names a span of the text it has now
        seed(a, 2, chapter("Shared Ground", shared));

        JsonNode after = getJson("/api/books/" + b + "/overlaps");
        assertThat(after.at("/overlaps/0/sections/0/mine/readerPath").asString()).contains("&hl=");
        assertThat(after.at("/overlaps/0/sections/0/theirs/readerPath").asString()).startsWith("/books/" + a
                + "/read?page=").doesNotContain("&hl=");
    }

    @Test
    void theKnowledgeEndpointsAnswer404ForABookThatDoesNotExist() throws Exception {
        UUID unknown = UUID.randomUUID();

        for (String path : new String[] {"/knowledge", "/references", "/cited-by", "/overlaps"}) {
            mvc.perform(get("/api/books/" + unknown + path)).andExpect(status().isNotFound());
        }
    }
}
