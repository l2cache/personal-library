package com.personallibrary.model;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Base64;
import java.util.List;
import java.util.Map;

import com.personallibrary.AbstractIntegrationTest;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** Images sent with a generation call reach the stub vendor and are logged by description, never as bytes. */
class MediaAttachmentIT extends AbstractIntegrationTest {

    private static final PromptDirectory PROMPTS = new PromptDirectory();

    static {
        PROMPTS.write("test/echo.md", PromptDirectory.prompt(1, "[text]", "## User\n{{text}}\n"));
    }

    @DynamicPropertySource
    static void promptsDirectory(DynamicPropertyRegistry registry) {
        registry.add("personal-library.prompts.directory", () -> PROMPTS.root.toString());
    }

    @Autowired
    GenerationGateway generation;
    @Autowired
    JdbcClient jdbc;

    @Test
    void theCallLogRecordsTypeSizeHashAndSourceOfAnAttachmentButNotItsBytes() {
        byte[] image = new byte[2048];
        new java.util.Random(7).nextBytes(image);
        MediaAttachment attachment = new MediaAttachment("image/png", image, "book:123/COVER");

        GenerationResult result = generation.complete(PromptCall.of("test/echo", Map.of("text", "look"),
                CallContext.of("test.media")).withAttachments(List.of(attachment)));

        Map<String, Object> row = jdbc.sql("SELECT request::text AS request, parameters::text AS parameters"
                + " FROM llm_call WHERE id = :id").param("id", result.callId()).query().singleRow();
        String request = (String) row.get("request");
        assertThat(request).contains("\"attachments\"").contains("image/png").contains("2048")
                .contains(attachment.sha256()).contains("book:123/COVER");
        assertThat(request).doesNotContain(Base64.getEncoder().encodeToString(image).substring(0, 40));
        assertThat((String) row.get("parameters")).doesNotContain("attachments");
    }

    @Test
    void aCallWithoutAttachmentsLogsNone() {
        GenerationResult result = generation.complete(PromptCall.of("test/echo", Map.of("text", "plain"),
                CallContext.of("test.media")));

        String request = jdbc.sql("SELECT request::text FROM llm_call WHERE id = :id").param("id", result.callId())
                .query(String.class).single();
        assertThat(request).doesNotContain("attachments");
    }
}
