package com.personallibrary.model;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import com.personallibrary.AbstractIntegrationTest;

/** How the prompt directory is read: validation, fallback to the packaged copy, listing, versions and revisions. */
class PromptFilesIT extends AbstractIntegrationTest {

    private static final PromptDirectory PROMPTS = new PromptDirectory();

    @DynamicPropertySource
    static void promptsDirectory(DynamicPropertyRegistry registry) {
        registry.add("personal-library.prompts.directory", () -> PROMPTS.root.toString());
    }

    @Autowired
    PromptRepository prompts;
    @Autowired
    GenerationGateway gateway;
    @Autowired
    JdbcClient jdbc;

    @Test
    void anUnclosedSectionIsInvalidAndTheLastValidRevisionStaysInUse() {
        PROMPTS.write("test/hot.md", PromptDirectory.prompt(1, "[word]", "## User\nfine {{word}}\n"));
        PromptDocument good = prompts.get("test/hot");

        PROMPTS.write("test/hot.md", PromptDirectory.prompt(2, "[word]", "## User\n{{#word}}never closed\n"));
        PromptStatus status = prompts.status("test/hot");

        assertThat(status.valid()).isFalse();
        assertThat(status.error()).contains("does not compile");
        assertThat(status.active().revisionId()).isEqualTo(good.revisionId());
        assertThat(prompts.revisions("test/hot")).extracting(PromptRevision::version).containsOnly(1);
    }

    @Test
    void aFileThatWasNeverValidFallsBackToThePackagedCopyAndStillReportsItsError() {
        PROMPTS.write("system/ping.md", "---\nversion: 1\nrole: generation\n---\nbroken\n");

        PromptStatus status = prompts.status("system/ping");

        assertThat(status.valid()).isFalse();
        assertThat(status.error()).contains("vendor is required");
        assertThat(status.active()).isNotNull();
        assertThat(status.active().origin()).isEqualTo("classpath");
        assertThat(prompts.get("system/ping").version()).isEqualTo(1);
        assertThat(prompts.list()).filteredOn(s -> s.id().equals("system/ping")).singleElement()
                .satisfies(s -> assertThat(s.error()).isNotNull());
    }

    @Test
    void aVersionThatGoesBackwardsIsAcceptedButWarnedAbout() {
        PROMPTS.write("test/versions.md", PromptDirectory.prompt(3, "[word]", "## User\nthree {{word}}\n"));
        assertThat(prompts.status("test/versions").warning()).isNull();

        PROMPTS.write("test/versions.md", PromptDirectory.prompt(2, "[word]", "## User\ntwo {{word}}\n"));
        PromptStatus status = prompts.status("test/versions");

        assertThat(status.valid()).isTrue();
        assertThat(status.active().version()).isEqualTo(2);
        assertThat(status.warning()).contains("Version 2").contains("version 3");

        PROMPTS.write("test/versions.md", PromptDirectory.prompt(4, "[word]", "## User\nfour {{word}}\n"));
        assertThat(prompts.status("test/versions").warning()).isNull();
    }

    @Test
    void revertingToOlderContentMakesThatRevisionTheLatestActivation() {
        String first = PromptDirectory.prompt(1, "[word]", "## User\nalpha {{word}}\n");
        PROMPTS.write("test/revert.md", first);
        UUIDHolder a = new UUIDHolder(prompts.get("test/revert").revisionId());
        PROMPTS.write("test/revert.md", PromptDirectory.prompt(2, "[word]", "## User\nbeta {{word}}\n"));
        UUIDHolder b = new UUIDHolder(prompts.get("test/revert").revisionId());
        assertThat(prompts.revisions("test/revert")).extracting(PromptRevision::id).containsExactly(b.id, a.id);

        PROMPTS.write("test/revert.md", first);
        PromptDocument reverted = prompts.get("test/revert");

        assertThat(reverted.revisionId()).isEqualTo(a.id);
        List<PromptRevision> revisions = prompts.revisions("test/revert");
        assertThat(revisions).extracting(PromptRevision::id).containsExactly(a.id, b.id);
        assertThat(revisions.get(0).lastActivatedAt()).isAfter(revisions.get(1).lastActivatedAt());
        assertThat(prompts.revisions("test/revert")).hasSize(2);
    }

    private record UUIDHolder(java.util.UUID id) {
    }

    @Test
    void filesThatAreNotPromptsAreIgnoredAndUnusableNamesAreReported() {
        PROMPTS.write("README.md", "# Prompts\nnot a prompt");
        PROMPTS.write("test/README.md", "# also not a prompt");
        PROMPTS.write("test/_draft.md", "notes");
        PROMPTS.write("test/my prompt.md", PromptDirectory.prompt(1, "[]", "x"));

        List<PromptStatus> list = prompts.list();

        assertThat(list).extracting(PromptStatus::id).doesNotContain("README", "test/README", "test/_draft");
        assertThat(list).filteredOn(s -> s.id().equals("test/my prompt")).singleElement().satisfies(s -> {
            assertThat(s.valid()).isFalse();
            assertThat(s.error()).contains("cannot be a prompt id");
        });
    }

    @Test
    void aHalfWrittenFileIsNotRecordedAndTheCompleteOneIsPickedUp() {
        PROMPTS.write("test/partial.md", PromptDirectory.prompt(1, "[word]", "## User\nready {{word}}\n"));
        prompts.get("test/partial");
        long before = jdbc.sql("SELECT count(*) FROM prompt_revision WHERE prompt_id = 'test/partial'")
                .query(Long.class).single();

        PROMPTS.write("test/partial.md", "---\nversion: 2\nrole: gener"); // writer got this far
        PromptStatus half = prompts.status("test/partial");
        PROMPTS.write("test/partial.md", PromptDirectory.prompt(2, "[word]", "## User\ncomplete {{word}}\n"));
        PromptStatus whole = prompts.status("test/partial");

        assertThat(half.valid()).isFalse();
        assertThat(half.active().version()).isEqualTo(1);
        assertThat(whole.valid()).isTrue();
        assertThat(whole.active().version()).isEqualTo(2);
        assertThat(jdbc.sql("SELECT count(*) FROM prompt_revision WHERE prompt_id = 'test/partial'")
                .query(Long.class).single()).isEqualTo(before + 1);
    }

    @Test
    void aTemplateThatFailsAtRenderTimeIsReportedAsPromptRenderFailed() {
        PROMPTS.write("test/render.md", PromptDirectory.prompt(1, "[word]", "## User\n{{word.inner}}\n"));

        org.assertj.core.api.Assertions.assertThatThrownBy(() -> gateway.complete(
                PromptCall.of("test/render", Map.of("word", "x"), CallContext.of("files.render"))))
                .isInstanceOf(ModelException.class).extracting("code").isEqualTo("PROMPT_RENDER_FAILED");
    }
}
