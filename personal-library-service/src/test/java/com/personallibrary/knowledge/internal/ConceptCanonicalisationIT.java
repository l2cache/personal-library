package com.personallibrary.knowledge.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/**
 * Concepts of different books become one concept of the library: a name that is a concept's name is that concept without a
 * question, a name the decision says is an existing concept becomes its alias, a name it says nothing about is new, and
 * a run that repeats asks nothing.
 */
class ConceptCanonicalisationIT extends AbstractKnowledgeIT {

    @Test
    void aliasesAcrossTwoBooksMergeAndNewCreatesAConcept() throws Exception {
        String suffix = Long.toString(System.nanoTime());
        UUID first = book("Canon First " + suffix, null, chapter("Builders", prose(900, "builders", "factories")));
        engine.runUntilIdle();
        assertThat(count("SELECT count(*) FROM concept_mention m WHERE m.book_id = ?", first)).isPositive();
        int before = count("SELECT count(*) FROM concept");

        // the second book calls the first one's concept "constructors"; "gardening" is nothing the library has
        knowledge.sameAs.put("constructors", "Builders");
        UUID second = book("Canon Second " + suffix, null, chapter("Constructors", prose(900, "constructors",
                "factories", "gardening")));
        engine.runUntilIdle();

        assertThat(stageStatus(second, "LINK_KNOWLEDGE")).isEqualTo("DONE");
        UUID builders = jdbc.queryForObject("SELECT id FROM concept WHERE normalized_name = 'builders'", UUID.class);
        assertThat(jdbc.queryForObject("SELECT how FROM book_concept_link WHERE book_id = ? AND normalized_name ="
                + " 'constructors'", String.class, second)).isEqualTo("MERGED");
        assertThat(jdbc.queryForObject("SELECT concept_id FROM book_concept_link WHERE book_id = ? AND normalized_name ="
                + " 'constructors'", UUID.class, second)).isEqualTo(builders);
        assertThat(jdbc.queryForList("SELECT alias FROM concept_alias WHERE concept_id = ?", String.class, builders))
                .containsExactly("Constructors");
        assertThat(count("SELECT count(*) FROM concept WHERE normalized_name = 'constructors'")).isZero();
        assertThat(count("SELECT count(DISTINCT book_id) FROM concept_mention WHERE concept_id = ?", builders))
                .as("both books speak of the one concept").isEqualTo(2);
        assertThat(stageSummary(second, "LINK_KNOWLEDGE")).contains("1 merged with concepts of other books, 0 merged"
                + " with concepts of this book");
        // the same name in both books is the same concept without a question
        assertThat(jdbc.queryForObject("SELECT how FROM book_concept_link WHERE book_id = ? AND normalized_name ="
                + " 'factories'", String.class, second)).isEqualTo("EXACT");
        // a name the decision knows nothing about is a new concept
        assertThat(jdbc.queryForObject("SELECT how FROM book_concept_link WHERE book_id = ? AND normalized_name ="
                + " 'gardening'", String.class, second)).isEqualTo("NEW");
        assertThat(count("SELECT count(*) FROM concept WHERE normalized_name = 'gardening'")).isEqualTo(1);
        assertThat(count("SELECT count(*) FROM concept")).isEqualTo(before + 1);
        assertThat(decisionCalls(second, "knowledge/merge-concepts")).isPositive();

        // the API tells the same: the concept, its aliases, both books, and the shared concepts of the second book
        JsonNode concept = json.readTree(mvc.perform(get("/api/concepts/" + builders)).andReturn().getResponse()
                .getContentAsString());
        assertThat(concept.at("/aliases/0").asString()).isEqualTo("Constructors");
        assertThat(concept.at("/books").size()).isEqualTo(2);
        JsonNode view = json.readTree(mvc.perform(get("/api/books/" + second + "/knowledge")).andReturn().getResponse()
                .getContentAsString());
        assertThat(view.at("/counts/conceptsInOtherBooks").asInt()).isEqualTo(2);
        List<String> shared = view.at("/concepts").valueStream().filter(c -> c.at("/alsoIn").size() > 0)
                .map(c -> c.at("/name").asString()).toList();
        assertThat(shared).containsExactlyInAnyOrder("Builders", "Factories");
        JsonNode list = json.readTree(mvc.perform(get("/api/concepts?shared=true&q=builders")).andReturn().getResponse()
                .getContentAsString());
        assertThat(list.at("/concepts/0/books").asInt()).isEqualTo(2);
    }

    @Test
    void aDecisionThatIsNotSureEnoughLeavesANewConceptAndARunThatRepeatsAsksNothing() throws Exception {
        String suffix = Long.toString(System.nanoTime());
        book("Canon Unsure First " + suffix, null, chapter("Builders", prose(900, "builders")));
        engine.runUntilIdle();
        knowledge.sameAs.put("constructors", "Builders");
        knowledge.unsure.add("constructors");
        UUID second = book("Canon Unsure Second " + suffix, null, chapter("Constructors", prose(900, "constructors")));

        engine.runUntilIdle();

        assertThat(jdbc.queryForObject("SELECT how FROM book_concept_link WHERE book_id = ? AND normalized_name ="
                + " 'constructors'", String.class, second)).isEqualTo("NEW_UNSURE");
        assertThat(count("SELECT count(*) FROM concept WHERE normalized_name = 'constructors'")).isEqualTo(1);
        assertThat(stageSummary(second, "LINK_KNOWLEDGE")).contains("1 not sure enough to merge");
        int asked = knowledge.mergeQuestions.get();
        int calls = decisionCalls(second, "knowledge/merge-concepts");
        assertThat(asked).isPositive();

        start(second);
        engine.runUntilIdle();

        assertThat(stageStatus(second, "LINK_KNOWLEDGE")).isEqualTo("DONE");
        assertThat(knowledge.mergeQuestions.get()).as("what was decided is not asked again").isEqualTo(asked);
        assertThat(decisionCalls(second, "knowledge/merge-concepts")).isEqualTo(calls);
        assertThat(stageSummary(second, "LINK_KNOWLEDGE")).contains("no model call");
    }

    @Test
    void aConceptOfABookThatNoLongerNamesItIsRemovedWithItsLastMention() throws Exception {
        String suffix = Long.toString(System.nanoTime());
        UUID book = book("Canon Gone " + suffix, null, chapter("Things", prose(900, "builders", "factories")));
        engine.runUntilIdle();
        assertThat(count("SELECT count(*) FROM concept WHERE normalized_name = 'factories'")).isEqualTo(1);

        seed(book, 2, chapter("Things", prose(900, "builders")));
        start(book);
        engine.runUntilIdle();

        assertThat(count("SELECT count(*) FROM concept WHERE normalized_name = 'factories'")).isZero();
        assertThat(count("SELECT count(*) FROM concept WHERE normalized_name = 'builders'")).isEqualTo(1);
    }
}
