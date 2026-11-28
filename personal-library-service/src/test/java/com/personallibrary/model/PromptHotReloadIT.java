package com.personallibrary.model;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import com.personallibrary.AbstractIntegrationTest;

class PromptHotReloadIT extends AbstractIntegrationTest {

    private static final PromptDirectory PROMPTS = new PromptDirectory();

    @DynamicPropertySource
    static void promptsDirectory(DynamicPropertyRegistry registry) {
        registry.add("personal-library.prompts.directory", () -> PROMPTS.root.toString());
    }

    @Autowired
    GenerationGateway gateway;
    @Autowired
    PromptRepository prompts;
    @Autowired
    JdbcClient jdbc;

    private GenerationResult call() {
        return gateway.complete(PromptCall.of("test/hot", Map.of("word", "w"), CallContext.of("test")));
    }

    @Test
    void editedFileTakesEffectOnTheNextCallWithANewRevision() {
        PROMPTS.write("test/hot.md", PromptDirectory.prompt(1, "[word]", "## User\nfirst {{word}}\n"));
        GenerationResult before = call();

        PROMPTS.write("test/hot.md", PromptDirectory.prompt(2, "[word]", "## User\nsecond {{word}}\n"));
        GenerationResult after = call();

        assertThat(before.text()).isEqualTo("first w");
        assertThat(before.promptVersion()).isEqualTo(1);
        assertThat(after.text()).isEqualTo("second w");
        assertThat(after.promptVersion()).isEqualTo(2);
        assertThat(after.promptRevisionId()).isNotEqualTo(before.promptRevisionId());
        assertThat(prompts.revisions("test/hot")).extracting(PromptRevision::version).contains(1, 2);
        assertThat(jdbc.sql("SELECT prompt_version FROM llm_call WHERE id = :id").param("id", after.callId())
                .query(Integer.class).single()).isEqualTo(2);
    }

    @Test
    void editWithoutVersionBumpIsStillANewRevision() {
        PROMPTS.write("test/hot.md", PromptDirectory.prompt(5, "[word]", "## User\nalpha {{word}}\n"));
        GenerationResult a = call();
        PROMPTS.write("test/hot.md", PromptDirectory.prompt(5, "[word]", "## User\nbeta {{word}}\n"));
        GenerationResult b = call();

        assertThat(b.promptRevisionId()).isNotEqualTo(a.promptRevisionId());
        assertThat(b.promptVersion()).isEqualTo(5);
    }

    @Test
    void invalidEditKeepsThePreviousRevisionAndReportsTheError() {
        PROMPTS.write("test/hot.md", PromptDirectory.prompt(1, "[word]", "## User\ngood {{word}}\n"));
        GenerationResult good = call();

        PROMPTS.write("test/hot.md", PromptDirectory.prompt(2, "[word]", "## User\nbad {{word}} {{typo}}\n"));
        GenerationResult stillGood = call();
        PromptStatus status = prompts.status("test/hot");

        assertThat(stillGood.text()).isEqualTo("good w");
        assertThat(stillGood.promptRevisionId()).isEqualTo(good.promptRevisionId());
        assertThat(status.valid()).isFalse();
        assertThat(status.error()).contains("{{typo}}");
        assertThat(status.active().version()).isEqualTo(1);

        PROMPTS.write("test/hot.md", PromptDirectory.prompt(3, "[word]", "## User\nfixed {{word}}\n"));
        assertThat(call().text()).isEqualTo("fixed w");
        assertThat(prompts.status("test/hot").valid()).isTrue();
    }

    @Test
    void promptsDirectoryWinsOverThePackagedCopyAndTheCopyIsTheFallback() {
        PROMPTS.write("system/ping.md", PromptDirectory.prompt(9, "[word]", "## User\nlocal ping {{word}}\n"));

        assertThat(prompts.get("system/ping").version()).isEqualTo(9);
        assertThat(prompts.get("system/ping").origin()).isEqualTo("file");

        try {
            java.nio.file.Files.delete(PROMPTS.root.resolve("system/ping.md"));
        } catch (java.io.IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
        assertThat(prompts.get("system/ping").origin()).isEqualTo("classpath");
        assertThat(prompts.get("system/ping").version()).isEqualTo(1);
    }
}
