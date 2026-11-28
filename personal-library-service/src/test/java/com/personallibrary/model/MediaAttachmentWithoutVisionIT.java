package com.personallibrary.model;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;

import com.personallibrary.AbstractIntegrationTest;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** A model whose catalog entry has no {@code vision} is called without the image; the call row says so. */
class MediaAttachmentWithoutVisionIT extends AbstractIntegrationTest {

    private static final PromptDirectory PROMPTS = new PromptDirectory();

    static {
        PROMPTS.write("test/echo.md", PromptDirectory.prompt(1, "[text]", "## User\n{{text}}\n"));
    }

    @DynamicPropertySource
    static void configuration(DynamicPropertyRegistry registry) {
        registry.add("personal-library.prompts.directory", () -> PROMPTS.root.toString());
        registry.add("personal-library.models.catalog[0].vendor", () -> "stub");
        registry.add("personal-library.models.catalog[0].model", () -> "stub");
        registry.add("personal-library.models.catalog[0].roles[0]", () -> "generation");
        registry.add("personal-library.models.catalog[0].roles[1]", () -> "embeddings");
        registry.add("personal-library.models.catalog[0].structured-output", () -> "true");
        registry.add("personal-library.models.catalog[0].dimensions", () -> "1024");
        registry.add("personal-library.models.catalog[0].vision", () -> "false");
    }

    @Autowired
    GenerationGateway generation;
    @Autowired
    ModelCatalog catalog;
    @Autowired
    JdbcClient jdbc;

    @Test
    void theImageIsDroppedAndTheCallStillSucceeds() {
        assertThat(catalog.capabilities("stub", "stub").vision()).isFalse();
        MediaAttachment attachment = new MediaAttachment("image/png", new byte[] {1, 2, 3}, "book:1/COVER");

        GenerationResult result = generation.complete(PromptCall.of("test/echo", Map.of("text", "look"),
                CallContext.of("test.media")).withAttachments(List.of(attachment)));

        assertThat(result.text()).isEqualTo("look");
        Map<String, Object> row = jdbc.sql("SELECT parameters::text AS parameters FROM llm_call WHERE id = :id")
                .param("id", result.callId()).query().singleRow();
        assertThat((String) row.get("parameters")).contains("ignored").contains("no image input");
    }
}
