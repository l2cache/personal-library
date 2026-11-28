package com.personallibrary.model;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import com.personallibrary.AbstractIntegrationTest;

/**
 * A prompt revision that is used for the first time inside the transaction of a caller must be recorded independently
 * of that transaction: the call log (its own transaction) refers to it, and a rollback of the caller must neither lose
 * the paid call nor leave the prompt pointing at a revision row that is gone.
 */
class PromptRevisionTransactionIT extends AbstractIntegrationTest {

    private static final PromptDirectory PROMPTS = new PromptDirectory();

    @DynamicPropertySource
    static void promptsDirectory(DynamicPropertyRegistry registry) {
        registry.add("personal-library.prompts.directory", () -> PROMPTS.root.toString());
    }

    @Autowired
    GenerationGateway gateway;
    @Autowired
    JdbcClient jdbc;
    @Autowired
    PlatformTransactionManager transactions;

    private GenerationResult call(String purpose) {
        return gateway.complete(PromptCall.of("test/txn", Map.of("text", "hello"), CallContext.of(purpose)));
    }

    private long rows(String purpose) {
        return jdbc.sql("SELECT count(*) FROM llm_call WHERE purpose = :p").param("p", purpose).query(Long.class)
                .single();
    }

    @Test
    void firstUseInsideACallerTransactionIsLoggedAndCommitted() {
        PROMPTS.write("test/txn.md", PromptDirectory.prompt(1, "[text]", "## User\nfirst {{text}}\n"));

        GenerationResult result = new TransactionTemplate(transactions).execute(status -> {
            jdbc.sql("SELECT 1").query(Integer.class).single(); // the caller's transaction is really open
            return call("txn.commit");
        });

        assertThat(result.text()).isEqualTo("first hello");
        assertThat(rows("txn.commit")).isEqualTo(1);
        assertThat(jdbc.sql("SELECT count(*) FROM prompt_revision WHERE id = :id").param("id", result.promptRevisionId())
                .query(Long.class).single()).isEqualTo(1);
    }

    @Test
    void rollbackOfTheCallerKeepsTheLogRowAndTheNextCallStillWorks() {
        PROMPTS.write("test/txn.md", PromptDirectory.prompt(2, "[text]", "## User\nsecond {{text}}\n"));

        GenerationResult inside = new TransactionTemplate(transactions).execute(status -> {
            jdbc.sql("SELECT 1").query(Integer.class).single();
            GenerationResult r = call("txn.rollback.first");
            status.setRollbackOnly();
            return r;
        });
        GenerationResult after = call("txn.rollback.second");

        assertThat(after.text()).isEqualTo("second hello");
        assertThat(after.promptRevisionId()).isEqualTo(inside.promptRevisionId());
        assertThat(rows("txn.rollback.first")).isEqualTo(1);
        assertThat(rows("txn.rollback.second")).isEqualTo(1);
        UUID revision = inside.promptRevisionId();
        assertThat(jdbc.sql("SELECT count(*) FROM prompt_revision WHERE id = :id").param("id", revision)
                .query(Long.class).single()).isEqualTo(1);
        assertThat(jdbc.sql("SELECT count(*) FROM llm_call WHERE prompt_revision_id = :id").param("id", revision)
                .query(Long.class).single()).isEqualTo(2);
    }
}
