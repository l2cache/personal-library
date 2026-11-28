package com.personallibrary.knowledge.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.personallibrary.organization.TagService;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import tools.jackson.databind.JsonNode;

/** The tag half of the classification: proposals, vocabulary control, the owner's rights, memoisation and outages. */
class ClassifyStageIT extends AbstractClassifyIT {

    @Autowired
    TagService tagService;

    @Test
    void modelTagsAppearBesideTheOwnersTagWithTheirProvenance() throws Exception {
        UUID id = uploadAndClassify("Kotlin Domain Modeling", "DSL");

        assertThat(stageStatus(id, "CLASSIFY")).isEqualTo("DONE");
        assertThat(tags(id)).containsEntry("DSL", "USER").containsEntry("Kotlin", "MODEL")
                .containsEntry("Domain", "MODEL").containsEntry("Modeling", "MODEL");
        JsonNode kotlin = tag(id, "Kotlin");
        assertThat(kotlin.get("confidence").asDouble()).isEqualTo(0.9);
        UUID call = UUID.fromString(kotlin.get("llmCallId").asText());
        assertThat(jdbc.queryForObject("SELECT mode FROM llm_call WHERE id = ?", String.class, call))
                .isEqualTo("DECISION");
        assertThat(jdbc.queryForObject("SELECT prompt_id FROM llm_call WHERE id = ?", String.class, call))
                .isEqualTo("organization/book-tags");
        assertThat(tag(id, "DSL").get("llmCallId").isNull()).isTrue();
        // the labels the model introduced are model tags of the vocabulary, with the meaning they were proposed with
        assertThat(jdbc.queryForObject("SELECT origin FROM tag WHERE normalized_name = 'kotlin'", String.class))
                .isEqualTo("MODEL");
        assertThat(jdbc.queryForObject("SELECT description FROM tag WHERE normalized_name = 'kotlin'", String.class))
                .isNotBlank();
        // one proposal, decisions online; the owner's tag was evidence and was not asked about
        assertThat(calls(id, "CLASSIFY_PROPOSE", "ONLINE")).isEqualTo(1);
        assertThat(decisionCalls(id, "organization/book-tags")).isEqualTo(1);
        assertThat(stageSummary(id, "CLASSIFY")).contains("3 tags assigned");
    }

    @Test
    void theBookIsReadyForQuestionsWhateverCLASSIFYDoes() throws Exception {
        controls.failPropose = true;
        UUID id = upload("Kotlin Waiting", null);

        engine.runUntilIdle();

        assertThat(stageStatus(id, "CLASSIFY")).isEqualTo("PENDING");
        assertThat(stageSummary(id, "CLASSIFY")).startsWith("Waiting:");
        assertThat(jdbc.queryForObject("SELECT attempts FROM processing_job WHERE book_id = ? AND stage = 'CLASSIFY'",
                Integer.class, id)).isZero();
        assertThat(indexingStatus(id)).isEqualTo("READY");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM book_question_readiness WHERE book_id = ?",
                Integer.class, id)).isEqualTo(1);
        mvcProcessing(id).andExpect(jsonPath("$.indexingStatus").value("READY"))
                .andExpect(jsonPath("$.stages[?(@.stage=='CLASSIFY')].enrichment").value(true));
        assertThat(tags(id)).isEmpty(); // nothing is guessed in place of the model

        controls.failPropose = false;
        jdbc.update("UPDATE processing_job SET run_after = now() WHERE book_id = ?", id);
        engine.runUntilIdle();

        assertThat(stageStatus(id, "CLASSIFY")).isEqualTo("DONE");
        assertThat(tags(id)).containsKey("Kotlin");
    }

    private org.springframework.test.web.servlet.ResultActions mvcProcessing(UUID id) throws Exception {
        return mvc.perform(get("/api/books/" + id + "/processing")).andExpect(status().isOk());
    }

    @Test
    void aFailedClassifyDoesNotFailTheBook() throws Exception {
        UUID id = uploadAndClassify("Kotlin Failing");
        jdbc.update("UPDATE processing_job SET status = 'FAILED', error = 'boom' WHERE book_id = ? AND stage = 'CLASSIFY'", id);
        jdbc.update("UPDATE book SET indexing_status = 'RUNNING' WHERE id = ?", id);

        mvc.perform(post("/api/books/" + id + "/indexing").contentType("application/json")
                .content("{\"mode\":\"SYNC\"}")).andExpect(status().isOk()); // recomputes the status

        assertThat(indexingStatus(id)).isEqualTo("READY");
    }

    @Test
    void aVendorOutageBetweenTheStepsKeepsWhatWasAnswered() throws Exception {
        controls.failDecisions = true;
        UUID id = upload("Kotlin Domain Modeling", null);

        engine.runUntilIdle();

        assertThat(stageStatus(id, "CLASSIFY")).isEqualTo("PENDING");
        assertThat(controls.proposeRequests.get()).isEqualTo(1);
        controls.failDecisions = false;
        jdbc.update("UPDATE processing_job SET run_after = now() WHERE book_id = ?", id);
        engine.runUntilIdle();

        assertThat(stageStatus(id, "CLASSIFY")).isEqualTo("DONE");
        assertThat(controls.proposeRequests.get()).as("the proposal was not paid for again").isEqualTo(1);
        assertThat(tags(id)).containsKey("Kotlin");
    }

    @Test
    void whatTheOwnerRemovedStaysRemovedAndRunsAreRepeatable() throws Exception {
        UUID id = uploadAndClassify("Kotlin Domain Modeling", "DSL");
        UUID kotlin = UUID.fromString(tag(id, "Kotlin").get("id").asText());

        mvc.perform(delete("/api/books/" + id + "/tags/" + kotlin)).andExpect(status().isOk());
        reclassify(id);

        assertThat(tags(id)).doesNotContainKey("Kotlin").containsKey("Domain").containsEntry("DSL", "USER");
        assertThat(rejectedTags(id)).containsExactly("Kotlin");
        // the same run again changes nothing
        Map<String, String> before = tags(id);
        reclassify(id);
        assertThat(tags(id)).isEqualTo(before);
        assertThat(rejectedTags(id)).containsExactly("Kotlin");
        // restoring brings the tag back with its provenance, and a later run keeps it
        mvc.perform(post("/api/books/" + id + "/tags/" + kotlin + "/restore")).andExpect(status().isOk());
        reclassify(id);
        assertThat(tags(id)).containsEntry("Kotlin", "MODEL");
    }

    @Test
    void aNewRunReplacesTheModelsTagsAndNeverTheOwners() throws Exception {
        UUID id = uploadAndClassify("Kotlin Domain Modeling", "DSL");
        // the owner takes over one of the model's tags
        mvc.perform(post("/api/books/" + id + "/tags").contentType("application/json").content("{\"name\":\"Domain\"}"))
                .andExpect(status().isOk());
        controls.labels = List.of("Gardening");
        controls.applies.put("gardening", 0.95);
        controls.applies.put("kotlin", 0.05);
        controls.applies.put("modeling", 0.05);

        reclassify(id);

        assertThat(tags(id)).containsEntry("Gardening", "MODEL").containsEntry("Domain", "USER")
                .containsEntry("DSL", "USER").doesNotContainKeys("Kotlin", "Modeling");
    }

    @Test
    void aRepeatedRunWithUnchangedInputsCostsNothing() throws Exception {
        UUID id = uploadAndClassify("Kotlin Domain Modeling");
        int proposals = controls.proposeRequests.get();
        int decisions = controls.decisionRequests.get();
        int rows = jdbc.queryForObject("SELECT count(*) FROM llm_call WHERE book_id = ?", Integer.class, id);
        Map<String, String> before = tags(id);

        runAgain(id);

        assertThat(stageStatus(id, "CLASSIFY")).isEqualTo("DONE");
        assertThat(controls.proposeRequests.get()).isEqualTo(proposals);
        assertThat(controls.decisionRequests.get()).isEqualTo(decisions);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM llm_call WHERE book_id = ?", Integer.class, id))
                .isEqualTo(rows);
        assertThat(tags(id)).isEqualTo(before);
        assertThat(stageSummary(id, "CLASSIFY")).contains("no model call");
    }

    @Test
    void aProposalThatMeansAnExistingTagUsesTheExistingTag() throws Exception {
        tagService.create("Domain-driven design", "Modelling software around the business domain");
        tagService.create("Kotlin", null);
        controls.labels = List.of("kotlin", "Domain driven designs");
        controls.sameAs.put("domain driven designs", "Domain-driven design");
        controls.applies.put("domain-driven design", 0.9);
        UUID id = uploadAndClassify("Kotlin Domain Modeling");

        assertThat(tags(id)).containsEntry("Kotlin", "MODEL").containsEntry("Domain-driven design", "MODEL");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM tag", Integer.class)).isGreaterThanOrEqualTo(2);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM tag WHERE normalized_name LIKE 'domain%'", Integer.class))
                .isEqualTo(1);
        // "kotlin" folds to the existing tag: no decision; the near-duplicate spelling got one
        assertThat(decisionCalls(id, "organization/tag-canonical")).isEqualTo(1);
        JsonNode report = json.readTree(mvc.perform(get("/api/books/" + id + "/classification")).andReturn()
                .getResponse().getContentAsString()).get("report");
        assertThat(report.get("proposals").findValuesAsString("outcome")).containsExactly("EXISTING", "EXISTING");
    }

    @Test
    void aProposalNoExistingTagMatchesBecomesANewTagOnlyWhenTheBookIsAboutIt() throws Exception {
        tagService.create("Kotlin multiplatform", null);
        controls.labels = List.of("Kotlin");
        controls.sameAs.put("kotlin", "NONE_OF_THESE");
        UUID id = uploadAndClassify("Kotlin Domain Modeling");

        assertThat(tags(id)).containsEntry("Kotlin", "MODEL");
        assertThat(jdbc.queryForObject("SELECT origin FROM tag WHERE normalized_name = 'kotlin'", String.class))
                .isEqualTo("MODEL");
    }

    @Test
    void aBelowThresholdAnswerMeansNotAssigned() throws Exception {
        controls.labels = List.of("Kotlin", "Cooking");
        controls.applies.put("kotlin", 0.69);   // accept-at 0.70
        controls.applies.put("cooking", 0.1);
        UUID id = uploadAndClassify("Kotlin Domain Modeling");

        assertThat(tags(id)).isEmpty();
        assertThat(stageSummary(id, "CLASSIFY")).contains("No tag assigned");
    }

    @Test
    void aBookMayIntroduceOnlyAFewNewLabels() throws Exception {
        controls.labels = List.of("Alpha topic", "Beta topic", "Gamma topic", "Delta topic", "Epsilon topic");
        for (String label : controls.labels) {
            controls.applies.put(label.toLowerCase(), 0.95);
        }
        UUID id = uploadAndClassify("Kotlin Domain Modeling");

        assertThat(tags(id)).containsOnlyKeys("Alpha topic", "Beta topic", "Gamma topic");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM tag", Integer.class)).isEqualTo(3);
        JsonNode report = json.readTree(mvc.perform(get("/api/books/" + id + "/classification")).andReturn()
                .getResponse().getContentAsString()).get("report");
        assertThat(report.get("proposals").findValuesAsString("outcome")).containsExactly("NEW", "NEW", "NEW", "CAPPED",
                "CAPPED");
    }

    @Test
    void theModelNeverAssignsATagTheOwnerRemovedEvenWhenItProposesItAgain() throws Exception {
        tagService.create("Kotlin", null);
        UUID first = uploadAndClassify("Kotlin Domain Modeling");
        UUID kotlin = UUID.fromString(tag(first, "Kotlin").get("id").asText());
        mvc.perform(delete("/api/books/" + first + "/tags/" + kotlin)).andExpect(status().isOk());
        controls.labels = List.of("Kotlin"); // proposed again, mapped to the tag the owner removed from this book

        reclassify(first);

        assertThat(tags(first)).doesNotContainKey("Kotlin");
        JsonNode report = json.readTree(mvc.perform(get("/api/books/" + first + "/classification")).andReturn()
                .getResponse().getContentAsString()).get("report");
        assertThat(report.get("proposals").get(0).get("outcome").asText()).isEqualTo("REJECTED");
        // another book is not affected by the removal
        UUID second = uploadAndClassify("Kotlin Domain Modeling Again");
        assertThat(tags(second)).containsKey("Kotlin");
    }

    @Test
    void classifyShowsInTheProcessingViewAndTheFilterFindsModelTags() throws Exception {
        UUID id = uploadAndClassify("Kotlin Domain Modeling");
        UUID kotlin = UUID.fromString(tag(id, "Kotlin").get("id").asText());

        mvcProcessing(id).andExpect(jsonPath("$.stages[?(@.stage=='CLASSIFY')].status").value("DONE"))
                .andExpect(jsonPath("$.stages[?(@.stage=='CLASSIFY')].summary").value(
                        org.hamcrest.Matchers.hasItem(org.hamcrest.Matchers.containsString("tags assigned"))));
        mvc.perform(get("/api/books").param("tagIds", kotlin.toString())).andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].id").value(id.toString()));
    }
}
