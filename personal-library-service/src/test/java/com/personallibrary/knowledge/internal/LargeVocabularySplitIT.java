package com.personallibrary.knowledge.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.Test;

/** A vocabulary beyond one request's budget is asked in several requests of the same decision. */
class LargeVocabularySplitIT extends AbstractClassifyIT {

    @Test
    void theWholeVocabularyIsAskedAboutSplitAcrossRequests() throws Exception {
        for (int i = 0; i < 1200; i++) {
            tagService.create("Vocabulary entry " + i, null);
        }
        controls.labels = List.of("Kotlin");
        controls.applies.put("vocabulary entry 1199", 0.95); // a tag the generation never proposed
        UUID id = uploadAndClassify("Kotlin Domain Modeling");

        assertThat(tags(id)).containsEntry("Vocabulary entry 1199", "MODEL").containsEntry("Kotlin", "MODEL");
        assertThat(decisionCalls(id, "organization/book-tags")).as("1,201 questions: more than one request")
                .isGreaterThan(1);
        List<String> splits = jdbc.queryForList("""
                SELECT parameters->>'split' FROM llm_call WHERE book_id = ? AND mode = 'DECISION'
                    AND prompt_id = 'organization/book-tags' ORDER BY started_at""", String.class, id);
        assertThat(splits).hasSizeGreaterThan(1).first().isEqualTo("1/" + splits.size());
        // one decision: the rows share the trace and the first is the parent of the others
        assertThat(jdbc.queryForObject("""
                SELECT count(DISTINCT trace_id) FROM llm_call WHERE book_id = ? AND mode = 'DECISION'
                    AND prompt_id = 'organization/book-tags'""", Integer.class, id)).isEqualTo(1);
        assertThat(stageSummary(id, "CLASSIFY")).contains("model request");
    }
}
