package com.personallibrary.model;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import com.personallibrary.AbstractIntegrationTest;

/**
 * One real batch per vendor with two or three tiny requests ({@code .\gradlew.bat liveTest}); a test skips itself when
 * its key variable is missing. Each test submits, follows the batch for {@code PL_LIVE_BATCH_WAIT_SECONDS} (default
 * 240) and then either checks the results (the vendor finished) or cancels the batch and checks that the rows are
 * closed. The report on the console says which of the two happened: a vendor's batch window is up to 12 or 24 hours, so
 * a result within a test run is not guaranteed. Keys are read from the process environment, never printed.
 */
@Tag("live")
@ActiveProfiles(profiles = {}, inheritProfiles = false)
class BatchLiveTest extends AbstractIntegrationTest {

    @DynamicPropertySource
    static void fastPolling(DynamicPropertyRegistry registry) {
        registry.add("personal-library.models.batch.min-poll", () -> "0s");
        registry.add("personal-library.models.batch.prepared-grace", () -> "1m");
    }

    @Autowired
    BatchGateway batches;
    @Autowired
    JdbcClient jdbc;
    @Autowired
    org.springframework.jdbc.core.JdbcTemplate template;

    private static Duration waitTime() {
        String seconds = System.getenv("PL_LIVE_BATCH_WAIT_SECONDS");
        return Duration.ofSeconds(seconds == null ? 240 : Long.parseLong(seconds));
    }

    private void run(String vendor, String stage, List<BatchGateway.Work> work) throws Exception {
        UUID book = com.personallibrary.retrieval.SeededPassages.book(template);
        var owner = new BatchGateway.Owner(book, stage, TraceContext.newTraceId());
        List<UUID> ids = batches.submit(owner, work);
        assertThat(ids).hasSize(1);
        Map<String, Object> batch = jdbc.sql("SELECT * FROM model_batch WHERE id = :id").param("id", ids.get(0))
                .query().singleRow();
        assertThat(batch).containsEntry("status", "SUBMITTED").containsEntry("vendor", vendor);
        assertThat(batch.get("vendor_batch_id")).isNotNull();
        assertThat(batch.get("expires_at")).isNotNull();
        System.out.println("LIVE batch " + vendor + ": submitted " + work.size() + " request(s), vendor batch id "
                + batch.get("vendor_batch_id") + ", expires " + batch.get("expires_at"));

        Instant until = Instant.now().plus(waitTime());
        while (batches.hasUnsettled(book, stage) && Instant.now().isBefore(until)) {
            batches.pollDue();
            Thread.sleep(10_000);
        }
        if (batches.hasUnsettled(book, stage)) {
            Map<String, Object> state = jdbc.sql("SELECT vendor_state, done_count, request_count, poll_count "
                    + "FROM model_batch WHERE id = :id").param("id", ids.get(0)).query().singleRow();
            System.out.println("LIVE batch " + vendor + ": still running after " + waitTime().toSeconds()
                    + " s (" + state + "); cancelling it");
            assertThat(batches.abandon(book, stage)).isEqualTo(1);
            assertThat(jdbc.sql("SELECT status FROM model_batch WHERE id = :id").param("id", ids.get(0))
                    .query(String.class).single()).isEqualTo("CANCELLED");
            assertThat(jdbc.sql("SELECT status FROM llm_call WHERE model_batch_id = :id").param("id", ids.get(0))
                    .query(String.class).list()).containsOnly("CANCELLED");
            return;
        }
        var settled = batches.settled(book, stage);
        assertThat(settled).hasSize(1);
        var items = settled.get(0).items();
        System.out.println("LIVE batch " + vendor + ": ended, " + items.stream().map(i -> i.key() + "=" + i.status())
                .toList());
        assertThat(items).hasSameSizeAs(work);
        assertThat(items).allMatch(BatchGateway.Item::answered);
        assertThat(jdbc.sql("""
                SELECT count(*) FROM llm_call WHERE model_batch_id = :id AND status = 'SUCCEEDED'
                    AND mode = 'BATCH' AND input_tokens > 0""").param("id", ids.get(0)).query(Long.class).single())
                .isEqualTo((long) work.size());
    }

    private static BatchGateway.Work ping(String key, String vendor) {
        return new BatchGateway.GenerationWork(key, PromptCall.of("system/ping", Map.of("word", "pong"),
                CallContext.of("live.batch")).withOverrides(new ModelOverride(vendor, null, null, null, null)));
    }

    private static BatchGateway.Work embed(String key, String vendor, String model) {
        List<String> texts = List.of("A bounded context is a boundary.", "Entities have identity.");
        return new BatchGateway.EmbeddingWork(key, vendor, model, texts, List.of("chunk:a", "chunk:b"),
                CallContext.of("live.batch"));
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "PL_ANTHROPIC_API_KEY", matches = ".+")
    void anthropicMessageBatch() throws Exception {
        run("anthropic", "LIVE_ANTHROPIC", List.of(ping("a", "anthropic"), ping("b", "anthropic"), ping("c", "anthropic")));
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "PL_OPENAI_API_KEY", matches = ".+")
    void openAiChatBatch() throws Exception {
        run("openai", "LIVE_OPENAI_CHAT", List.of(ping("a", "openai"), ping("b", "openai")));
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "PL_OPENAI_API_KEY", matches = ".+")
    void openAiEmbeddingBatch() throws Exception {
        run("openai", "LIVE_OPENAI_EMBED", List.of(embed("e1", "openai", "text-embedding-3-small"),
                embed("e2", "openai", "text-embedding-3-small")));
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "PL_VOYAGE_API_KEY", matches = ".+")
    void voyageEmbeddingBatch() throws Exception {
        run("voyage", "LIVE_VOYAGE_EMBED", List.of(embed("e1", "voyage", "voyage-4"), embed("e2", "voyage", "voyage-4")));
    }
}
