package com.personallibrary.knowledge.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

import java.util.UUID;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/**
 * The OVERLAP stage on seeded books: two books that share a section have a high overlap of that section pair with a topic
 * label from a concept both mention, books that share nothing have none, a pair the decision puts below the level is not
 * stored (and not asked about again), and a book that becomes ready later finds the pairs with the earlier ones.
 */
class OverlapStageIT extends AbstractKnowledgeIT {

    private JsonNode overlaps(UUID book) throws Exception {
        return json.readTree(mvc.perform(get("/api/books/" + book + "/overlaps")).andReturn().getResponse()
                .getContentAsString());
    }

    @Test
    void twoBooksSharingASectionHaveAHighSectionOverlapWithTheSharedConceptAsTopic() throws Exception {
        String suffix = Long.toString(System.nanoTime());
        String shared = prose(900, "aggregates");
        UUID a = book("Overlap A " + suffix, null, chapter("Shared Ground", shared), chapter("Only A", lore(900, "aa")));
        UUID unrelated = book("Overlap Far " + suffix, null, chapter("Far Away", lore(900, "zz")),
                chapter("Farther", lore(900, "yy")));
        engine.runUntilIdle();
        assertThat(stageStatus(a, "OVERLAP")).isEqualTo("DONE");
        assertThat(count("SELECT count(*) FROM book_overlap")).as("alone, or with an unrelated book: none").isZero();
        assertThat(stageSummary(unrelated, "OVERLAP")).contains("0 overlapping section pairs");
        assertThat(knowledge.overlapQuestions.get()).as("an unrelated book is not even asked about").isZero();

        UUID b = book("Overlap B " + suffix, null, chapter("Common Core", shared), chapter("Only B", lore(900, "bb")));
        engine.runUntilIdle();

        assertThat(stageStatus(b, "OVERLAP")).isEqualTo("DONE");
        assertThat(count("SELECT count(*) FROM section_overlap")).isEqualTo(1);
        var row = jdbc.queryForMap("SELECT * FROM section_overlap");
        assertThat(row.get("level")).isEqualTo("near-duplicate");
        assertThat((Double) row.get("similarity")).isGreaterThan(0.99);
        assertThat(row.get("topic_label")).isEqualTo("Aggregates");
        assertThat(row.get("topic_concept_id")).isNotNull();
        assertThat(java.util.Set.of(row.get("title_a"), row.get("title_b"))).containsExactlyInAnyOrder("Shared Ground",
                "Common Core");
        assertThat(count("SELECT count(*) FROM book_overlap")).isEqualTo(1);
        assertThat((Double) jdbc.queryForObject("SELECT score FROM book_overlap", Double.class)).isBetween(0.3, 0.7);
        assertThat(stageSummary(b, "OVERLAP")).contains("1 overlapping section pairs with 1 of 2 other books");
        assertThat(decisionCalls(b, "knowledge/section-overlap")).isPositive();
        assertThat(calls(b, "OVERLAP_CONFIRM", "ONLINE")).isZero();

        // seen from either book: the same pair, each with its own side first
        JsonNode fromB = overlaps(b);
        assertThat(fromB.at("/overlaps/0/other/id").asString()).isEqualTo(a.toString());
        assertThat(fromB.at("/overlaps/0/sections/0/mine/title").asString()).isEqualTo("Common Core");
        assertThat(fromB.at("/overlaps/0/sections/0/theirs/title").asString()).isEqualTo("Shared Ground");
        assertThat(fromB.at("/overlaps/0/sections/0/topic").asString()).isEqualTo("Aggregates");
        assertThat(fromB.at("/overlaps/0/sections/0/theirs/readerPath").asString()).startsWith("/books/" + a + "/read?page=");
        JsonNode fromA = overlaps(a);
        assertThat(fromA.at("/overlaps/0/other/id").asString()).isEqualTo(b.toString());
        assertThat(fromA.at("/overlaps/0/sections/0/mine/title").asString()).isEqualTo("Shared Ground");

        // a run that repeats asks nothing and writes the same
        int asked = knowledge.overlapQuestions.get();
        start(b);
        engine.runUntilIdle();
        assertThat(knowledge.overlapQuestions.get()).isEqualTo(asked);
        assertThat(stageSummary(b, "OVERLAP")).contains("0 asked, 1 remembered");
        assertThat(count("SELECT count(*) FROM section_overlap")).isEqualTo(1);
    }

    @Test
    void aPairBelowTheLevelIsNotStoredAndIsNotAskedAboutAgain() throws Exception {
        String suffix = Long.toString(System.nanoTime());
        String shared = prose(900, "aggregates");
        book("Level A " + suffix, null, chapter("Shared Ground", shared));
        engine.runUntilIdle();
        knowledge.overlapLevel = 1; // "same-topic": below overlapping
        UUID b = book("Level B " + suffix, null, chapter("Common Core", shared));

        engine.runUntilIdle();

        assertThat(stageStatus(b, "OVERLAP")).isEqualTo("DONE");
        assertThat(count("SELECT count(*) FROM section_overlap")).isZero();
        assertThat(count("SELECT count(*) FROM book_overlap")).isZero();
        assertThat(count("SELECT count(*) FROM overlap_check WHERE accepted = false")).isEqualTo(1);
        assertThat(count("SELECT count(*) FROM book_discovery_readiness WHERE book_id = ?", b)).as("still ready")
                .isEqualTo(1);
        int asked = knowledge.overlapQuestions.get();
        assertThat(asked).isPositive();

        start(b);
        engine.runUntilIdle();

        assertThat(knowledge.overlapQuestions.get()).isEqualTo(asked);
        assertThat(stageSummary(b, "OVERLAP")).contains("1 remembered");
    }

    @Test
    void whenTheDecisionNamesNoTopicTheHeadingsAreTheLabel() throws Exception {
        String suffix = Long.toString(System.nanoTime());
        String shared = prose(900, "aggregates");
        book("Heading A " + suffix, null, chapter("Shared Ground", shared));
        engine.runUntilIdle();
        knowledge.noTopic = true;
        UUID b = book("Heading B " + suffix, null, chapter("Common Core", shared));

        engine.runUntilIdle();

        var row = jdbc.queryForMap("SELECT * FROM section_overlap");
        assertThat(row.get("topic_concept_id")).isNull();
        assertThat((String) row.get("topic_label")).contains("Shared Ground").contains("Common Core");
        assertThat(b).isNotNull();
    }

    @Test
    void sectionsWithIdenticalTextAreAskedOnceAndEveryPairGetsTheVerdict() throws Exception {
        String suffix = Long.toString(System.nanoTime());
        String boilerplate = lore(900, "cc"); // no concept: the two pairs differ in nothing the question is made of
        UUID a = book("Twin A " + suffix, null, chapter("Foreword", boilerplate), chapter("Preface", boilerplate),
                chapter("Only A", lore(900, "aa")));
        engine.runUntilIdle();
        UUID b = book("Twin B " + suffix, null, chapter("Foreword", boilerplate), chapter("Only B", lore(900, "bb")));

        engine.runUntilIdle();

        assertThat(stageStatus(b, "OVERLAP")).as("two identical questions are not a failure").isEqualTo("DONE");
        assertThat(count("SELECT count(*) FROM section_overlap")).as("both pairs are stored").isEqualTo(2);
        assertThat(count("SELECT count(*) FROM overlap_check")).as("one verdict for the one question").isEqualTo(1);
        assertThat(knowledge.overlapQuestions.get()).as("asked once").isEqualTo(1);
        assertThat(stageSummary(b, "OVERLAP")).contains("2 overlapping section pairs");
        assertThat(a).isNotNull();
    }
}
