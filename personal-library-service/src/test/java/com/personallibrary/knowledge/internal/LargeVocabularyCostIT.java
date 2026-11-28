package com.personallibrary.knowledge.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * The cost of classifying one book does not grow with the vocabulary: the decision is asked about the book's own
 * proposals and the few tags of the vocabulary that are about what the book is about, and an unrelated tag created
 * elsewhere does not make the models be asked again.
 */
class LargeVocabularyCostIT extends AbstractClassifyIT {

    @org.springframework.beans.factory.annotation.Autowired
    TagRelevance relevance;
    @org.springframework.beans.factory.annotation.Autowired
    BookProfiles profiles;

    private Map<String, Object> usage(UUID book) {
        return jdbc.queryForMap("SELECT count(*) AS calls, coalesce(sum(input_tokens), 0) AS input, "
                + "coalesce(sum(output_tokens), 0) AS output FROM llm_call WHERE book_id = ?", book);
    }

    @Test
    void aVocabularyOf1500TagsAddsNoCostAndAnUnrelatedNewTagCostsNothing() throws Exception {
        for (int i = 0; i < 1500; i++) {
            tagService.create("Vocabulary entry " + i, "An unrelated subject number " + i);
        }
        tagService.create("Kotlin coroutines", "Structured concurrency in Kotlin");
        controls.labels = List.of("Kotlin");
        UUID id = uploadAndClassify("Kotlin Domain Modeling", "DSL");

        Map<String, Object> first = usage(id);
        System.out.println("COST requests=" + (controls.proposeRequests.get() + controls.decisionRequests.get())
                + " calls=" + first.get("calls") + " inputTokens=" + first.get("input") + " outputTokens="
                + first.get("output") + " tagsAsked=" + jdbc.queryForObject(
                        "SELECT (result->>'tagsAsked')::int FROM stage_model_result WHERE book_id = ? AND purpose = "
                                + "'REPORT'", Integer.class, id));
        assertThat(tags(id)).containsEntry("Kotlin", "MODEL");
        int asked = jdbc.queryForObject("SELECT (result->>'tagsAsked')::int FROM stage_model_result WHERE book_id = ?"
                + " AND purpose = 'REPORT'", Integer.class, id);
        assertThat(asked).as("proposals plus the top relevant tags, never the 1,501").isLessThanOrEqualTo(45);
        assertThat(decisionCalls(id, "organization/book-tags")).isEqualTo(1);

        // an unrelated tag elsewhere does not change what this book is asked
        int requests = controls.proposeRequests.get() + controls.decisionRequests.get();
        // a tag the selection does not take (the stub embeddings are arbitrary, so look which one that is)
        String unrelated = null;
        for (int i = 0; unrelated == null && i < 20; i++) {
            String name = "Medieval falconry " + i;
            UUID created = tagService.create(name, "Hunting with birds of prey").id();
            boolean taken = relevance.select(new com.personallibrary.shared.BookId(id), profiles.build(
                    new com.personallibrary.shared.BookId(id)), java.util.Set.of()).stream()
                    .anyMatch(t -> t.id().equals(created));
            if (!taken) {
                unrelated = name;
            }
        }
        assertThat(unrelated).isNotNull();
        mvc.perform(post("/api/books/" + id + "/classification/rerun")).andExpect(status().isAccepted());
        engine.runUntilIdle();
        assertThat(controls.proposeRequests.get() + controls.decisionRequests.get()).as("no paid request repeated")
                .isEqualTo(requests);
        assertThat(usage(id).get("calls")).isEqualTo(first.get("calls"));
    }
}
