package com.personallibrary.discovery;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/**
 * "What should I read next?": unfinished ready books ranked for the question, each with a reason tied to it; finished
 * books left out and named; honest results when nothing is left or nothing bears on the question.
 */
class NextReadsIT extends AbstractDiscoveryIT {

    static final String QUESTION = "how does the aggregate root keep its consistency boundary";
    static final String SHORT = "aggregate root consistency boundary";
    static final String ABOUT = "The aggregate root guards the consistency boundary of the aggregate and keeps it.";

    private JsonNode ask(String question) throws Exception {
        return postJson("/api/discovery/next-reads", "{\"question\": \"" + question + "\"}");
    }

    @Test
    void theReasonIsTiedToTheQuestionAndCitesTheBooksOwnPassage() throws Exception {
        Book roots = readyBook("Roots", "Dave Developer", ABOUT);
        readyBook("Gardens", "Bob Gardener", "Gardens need water and sunshine in the morning.");

        JsonNode run = ask(QUESTION);

        JsonNode reads = run.at("/nextReads/reads");
        assertThat(reads).hasSize(1);
        JsonNode read = reads.get(0);
        assertThat(read.at("/book/id").asString()).isEqualTo(roots.id().toString());
        assertThat(read.path("reason").asString()).contains(QUESTION);
        assertThat(read.path("support").asString()).isEqualTo("SUPPORTED");
        assertThat(read.path("basis").toString()).contains("passages bear on the question");
        assertThat(read.path("citations")).hasSize(1);
        JsonNode citation = run.path("citations").get(read.path("citations").get(0).asInt() - 1);
        assertThat(citation.path("bookId").asString()).isEqualTo(roots.id().toString());
        assertThat(citation.path("claim").asString()).isEqualTo(read.path("reason").asString());
        assertThat(run.at("/nextReads/candidates").asInt()).isEqualTo(2);
        assertThat(read.path("reasonStatus").asString()).isEqualTo("WRITTEN");
        // the book that bears on nothing is not dropped silently
        assertThat(run.at("/nextReads/withoutEvidence")).hasSize(1);
        assertThat(run.at("/nextReads/withoutEvidenceTotal").asInt()).isEqualTo(1);
        assertThat(run.at("/nextReads/withoutEvidence/0/title").asString()).startsWith("Gardens");
        assertThat(codes(run)).contains("BOOKS_WITHOUT_EVIDENCE");
        assertThat(run.path("promptVersions").has("discovery/next-reads")).isTrue();
    }

    @Test
    void aBookListedOnlyForItsConceptsSaysThatNoPassageBearsOnTheQuestion() throws Exception {
        Book concepts = readyBook("Concepts", "Cora Concept", "Zebras graze on the savannah all day long.");
        readyBook("Gardens", "Bob Gardener", "Gardens need water and sunshine in the morning.");
        mention(concept("aggregate root"), concepts, 0, "MENTIONS", "Mentioned in passing");

        JsonNode run = ask(QUESTION);

        JsonNode reads = run.at("/nextReads/reads");
        assertThat(reads).hasSize(1);
        assertThat(reads.get(0).path("reason").isNull()).isTrue();
        assertThat(reads.get(0).path("reasonStatus").asString()).isEqualTo("NO_PASSAGE");
        assertThat(codes(run)).contains("READS_WITHOUT_PASSAGE");
        assertThat(run.at("/nextReads/withoutEvidence")).hasSize(1);
    }

    @Test
    void finishedBooksAreExcludedAndNamed() throws Exception {
        Book finished = readyBook("Finished", "Fiona Finished", ABOUT);
        Book open = readyBook("Open", "Otto Open", ABOUT + " It also covers the same ground.");
        readingStatus(finished, "FINISHED");

        JsonNode run = ask(QUESTION);

        assertThat(run.at("/nextReads/reads")).hasSize(1);
        assertThat(run.at("/nextReads/reads/0/book/id").asString()).isEqualTo(open.id().toString());
        assertThat(run.at("/nextReads/excluded/0/id").asString()).isEqualTo(finished.id().toString());
        assertThat(codes(run)).contains("FINISHED_BOOKS_LEFT_OUT");
        run.path("citations").forEach(c -> assertThat(c.path("bookId").asString()).isNotEqualTo(finished.id().toString()));
    }

    @Test
    void whenEverythingIsFinishedTheResultSaysSo() throws Exception {
        Book only = readyBook("Only", "Otto Only", ABOUT);
        readingStatus(only, "FINISHED");

        JsonNode run = ask(QUESTION);

        assertThat(run.at("/nextReads/reads")).isEmpty();
        assertThat(codes(run)).contains("ALL_FINISHED");
        assertThat(run.at("/nextReads/excluded")).hasSize(1);
    }

    @Test
    void nothingThatBearsOnTheQuestionIsReportedNotInvented() throws Exception {
        readyBook("Gardens", "Bob Gardener", "Gardens need water and sunshine in the morning.");

        JsonNode run = ask(QUESTION);

        assertThat(run.at("/nextReads/reads")).isEmpty();
        assertThat(codes(run)).contains("NOTHING_RELEVANT");
        assertThat(run.path("citations")).isEmpty();
        assertThat(run.path("promptVersions").has("discovery/next-reads")).isFalse();
    }

    @Test
    void aBookThatMostlyOverlapsAFinishedBookIsRankedLowerAndTheCautionSaysWhy() throws Exception {
        Book finished = readyBook("Finished", "Fiona Finished", "Unrelated finished words about sailing ships.");
        Book twin = readyBook("Twin", "Tina Twin", ABOUT);
        Book fresh = readyBook("Fresh", "Fred Fresh", ABOUT);
        readingStatus(finished, "FINISHED");
        overlap(finished, twin, 0.8);

        JsonNode run = ask(QUESTION);

        JsonNode reads = run.at("/nextReads/reads");
        assertThat(reads).hasSize(2);
        assertThat(reads.get(0).at("/book/id").asString()).isEqualTo(fresh.id().toString());
        assertThat(reads.get(1).at("/book/id").asString()).isEqualTo(twin.id().toString());
        assertThat(reads.get(1).path("score").asDouble()).isLessThan(reads.get(0).path("score").asDouble());
        assertThat(reads.get(1).path("cautions").toString()).contains("80% of it overlaps").contains("which you finished");
        assertThat(reads.get(0).path("cautions")).isEmpty();
    }

    @Test
    void aBookReferredToByABookYouAreReadingGainsAndSaysWhy() throws Exception {
        Book current = readyBook("Current", "Cora Current", "Unrelated current words about sailing ships.");
        Book cited = readyBook("Cited", "Carl Cited", ABOUT);
        Book plain = readyBook("Plain", "Paul Plain", ABOUT);
        readingStatus(current, "READING");
        jdbc.update("""
                INSERT INTO work_reference (id, citing_book_id, normalized_key, title, raw_text, resolution, resolved_book_id)
                VALUES (gen_random_uuid(), ?, 'cited', 'Cited', 'Cited', 'RESOLVED', ?)""", current.id(), cited.id());

        JsonNode run = ask(QUESTION);

        JsonNode reads = run.at("/nextReads/reads");
        assertThat(reads.get(0).at("/book/id").asString()).isEqualTo(cited.id().toString());
        assertThat(reads.get(0).path("basis").toString()).contains("cited by \\\"" + "Current");
        assertThat(reads.get(1).at("/book/id").asString()).isEqualTo(plain.id().toString());
    }

    @Test
    void aReasonThatCitesAnotherBooksPassageIsDroppedAndTheBookStaysWithoutReason() throws Exception {
        readyBook("First", "Fiona First", ABOUT);
        readyBook("Second", "Sam Second", ABOUT);

        JsonNode run = ask(SHORT + " FOREIGNLABEL");

        JsonNode reads = run.at("/nextReads/reads");
        assertThat(reads).hasSize(2);
        long without = 0;
        for (JsonNode read : reads) {
            if (read.path("reason").isNull()) {
                without++;
                assertThat(read.path("support").asString()).isEqualTo("NONE");
                assertThat(read.path("citations")).isEmpty();
            } else {
                assertThat(read.path("support").asString()).isEqualTo("SUPPORTED");
            }
        }
        assertThat(without).isEqualTo(1);
    }

    @Test
    void anUnsupportedReasonIsShownMarkedAndAFailedSynthesisKeepsTheRanking() throws Exception {
        readyBook("First", "Fiona First", ABOUT);

        JsonNode marked = ask(SHORT + " UNSUPPORTED");
        assertThat(marked.at("/nextReads/reads/0/support").asString()).isEqualTo("UNSUPPORTED");
        assertThat(codes(marked)).contains("STATEMENTS_NOT_SUPPORTED");

        JsonNode failed = ask(SHORT + " GENFAIL");
        assertThat(failed.at("/nextReads/reads")).hasSize(1);
        assertThat(failed.at("/nextReads/reads/0/reason").isNull()).isTrue();
        assertThat(codes(failed)).contains("SYNTHESIS_UNAVAILABLE");
    }

    @Test
    void inputIsValidated() throws Exception {
        assertThat(postStatus("/api/discovery/next-reads", "{\"question\": \"\"}")).isEqualTo(400);
        assertThat(postStatus("/api/discovery/next-reads", "{\"question\": \"q\", \"limit\": 0}")).isEqualTo(400);
    }
}
