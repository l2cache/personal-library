package com.personallibrary.knowledge.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.test.context.ActiveProfiles;

/**
 * Opt-in check against the real vendors ({@code .\gradlew.bat liveTest --tests "*ClassifyLiveTest"}): the tag proposal
 * by Anthropic, the decisions by TypeSafe Jev, on a generated book about Kotlin and domain modelling with an owner
 * taxonomy. It prints the tags, the category and every model call with its tokens. The keys come from the process
 * environment and are never printed.
 */
@Tag("live")
@ActiveProfiles(profiles = {}, inheritProfiles = false)
@EnabledIfEnvironmentVariable(named = "PL_ANTHROPIC_API_KEY", matches = ".+")
@EnabledIfEnvironmentVariable(named = "PL_TYPESAFE_API_KEY", matches = ".+")
class ClassifyLiveTest extends AbstractClassifyIT {

    @Test
    void liveTagsAndCategoryOfABookAboutKotlinDomainModelling() throws Exception {
        var computing = categoryService.create("Computing", null);
        categoryService.create("Software engineering", computing.id());
        categoryService.create("Hardware", computing.id());
        categoryService.create("Cooking", null);
        tagService.create("Domain-driven design", null);
        tagService.create("Gardening", null);

        UUID id = uploadAndClassify("Kotlin Domain Modeling", "DSL");

        System.out.println("LIVE stage CLASSIFY: " + stageStatus(id, "CLASSIFY") + " - " + stageSummary(id, "CLASSIFY"));
        System.out.println("LIVE tags " + tags(id));
        System.out.println("LIVE categories " + mvc.perform(
                org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/api/books/" + id
                        + "/categories")).andReturn().getResponse().getContentAsString());
        long in = 0;
        long out = 0;
        int calls = 0;
        for (Map<String, Object> call : jdbc.queryForList("""
                SELECT purpose, prompt_id, mode, vendor, model, status, input_tokens, output_tokens
                FROM llm_call WHERE book_id = ? ORDER BY started_at""", id)) {
            System.out.println("LIVE   call " + call);
            calls++;
            in += call.get("input_tokens") == null ? 0 : ((Number) call.get("input_tokens")).longValue();
            out += call.get("output_tokens") == null ? 0 : ((Number) call.get("output_tokens")).longValue();
        }
        System.out.println("LIVE   calls=" + calls + " tokens in=" + in + " out=" + out);

        assertThat(stageStatus(id, "CLASSIFY")).isEqualTo("DONE");
        assertThat(tags(id)).containsEntry("DSL", "USER");
        assertThat(tags(id).values()).contains("MODEL");
        assertThat(tags(id)).doesNotContainKey("Gardening");
        assertThat(calls).isPositive();
    }
}
