package com.personallibrary.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import com.personallibrary.AbstractIntegrationTest;

class LlmCallLogIT extends AbstractIntegrationTest {

    private static final PromptDirectory PROMPTS = new PromptDirectory();

    static {
        PROMPTS.write("test/echo.md", PromptDirectory.prompt(2, "[text]", "## System\nBe exact.\n\n## User\n{{text}}\n"));
        PROMPTS.write("test/structured.md", "---\nversion: 1\nrole: generation\nvendor: anthropic\n"
                + "model: claude-opus-5-5\neffort: max\nmax-tokens: 500\noutput-schema: schemas/answer.json\n"
                + "variables: [question]\n---\n{{question}}\n");
        PROMPTS.write("schemas/answer.json",
                "{\"type\":\"object\",\"properties\":{\"answer\":{\"type\":\"string\"}},\"required\":[\"answer\"]}");
        PROMPTS.write("test/badjson.md", "---\nversion: 1\nrole: generation\nvendor: anthropic\n"
                + "model: claude-opus-5-5\noutput-schema: schemas/answer.json\nvariables: []\n---\nanything\n");
        PROMPTS.write("test/wrongshape.md", "---\nversion: 1\nrole: generation\nvendor: anthropic\n"
                + "model: claude-opus-5-5\noutput-schema: schemas/answer.json\nvariables: []\n---\nanything\n");
        PROMPTS.write("test/embeddings.md", "---\nversion: 1\nrole: embeddings\nvendor: openai\n"
                + "model: text-embedding-3-small\nvariables: []\n---\nnot a generation prompt\n");
        PROMPTS.write("test/render.md", PromptDirectory.prompt(1, "[word]", "## User\n{{word.inner}}\n"));
        PROMPTS.write("test/broken.md", "---\nversion: 1\nrole: generation\n---\nno vendor, never valid\n");
        PROMPTS.write("test/orphan.md", PromptDirectory.prompt(1, "[]", "no responder exists for this"));
        PROMPTS.write("test/tools.md", PromptDirectory.prompt(1, "[]", "use the tool"));
        PROMPTS.write("test/nultools.md", PromptDirectory.prompt(1, "[]", "use the tool"));
    }

    @DynamicPropertySource
    static void promptsDirectory(DynamicPropertyRegistry registry) {
        registry.add("personal-library.prompts.directory", () -> PROMPTS.root.toString());
    }

    @Autowired
    GenerationGateway generation;
    @Autowired
    EmbeddingGateway embeddings;
    @Autowired
    BatchGateway batches;
    @Autowired
    JdbcClient jdbc;
    @Autowired
    org.springframework.jdbc.core.JdbcTemplate template;
    @Autowired
    com.personallibrary.model.StubBatchControl stub;

    @org.junit.jupiter.api.AfterEach
    void resetStubBatch() {
        stub.reset();
    }

    private Map<String, Object> row(UUID id) {
        return jdbc.sql("SELECT * FROM llm_call WHERE id = :id").param("id", id).query().singleRow();
    }

    @Test
    void completeWritesOneRowWithEverythingNeededToAuditTheCall() {
        UUID trace = TraceContext.newTraceId();
        UUID book = UUID.randomUUID();

        GenerationResult result = TraceContext.run(trace, () -> generation.complete(PromptCall.of("test/echo",
                Map.of("text", "hello world"), CallContext.of("test.complete").forBook(book))));

        Map<String, Object> row = row(result.callId());
        assertThat(row).containsEntry("trace_id", trace).containsEntry("purpose", "test.complete")
                .containsEntry("role", "generation").containsEntry("mode", "ONLINE")
                .containsEntry("status", "SUCCEEDED").containsEntry("book_id", book)
                .containsEntry("prompt_id", "test/echo").containsEntry("prompt_version", 2)
                .containsEntry("prompt_revision_id", result.promptRevisionId())
                .containsEntry("vendor_requested", "anthropic").containsEntry("model_requested", "claude-haiku-5-5")
                .containsEntry("vendor", "stub").containsEntry("response_text", "hello world");
        assertThat((Integer) row.get("input_tokens")).isPositive();
        assertThat((Integer) row.get("output_tokens")).isPositive();
        assertThat((Long) row.get("latency_ms")).isNotNegative();
        assertThat(row.get("request").toString()).contains("Be exact.").contains("hello world");
        assertThat(row.get("parameters").toString()).contains("\"effort\": \"low\"")
                .contains("stub model profile");
        assertThat(result.model().substituted()).isTrue();
        assertThat(result.usage().input()).isEqualTo(row.get("input_tokens"));
    }

    @Test
    void streamDeliversDeltasAndWritesOneStreamRow() {
        List<String> deltas = new ArrayList<>();

        GenerationResult result = generation.stream(PromptCall.of("test/echo",
                Map.of("text", "one two three"), CallContext.of("test.stream")), deltas::add);

        assertThat(String.join("", deltas)).isEqualTo("one two three");
        assertThat(deltas).hasSizeGreaterThan(1);
        assertThat(row(result.callId())).containsEntry("mode", "STREAM").containsEntry("response_text",
                "one two three");
    }

    @Test
    void structuredOutputIsValidatedAndReturnedAsJson() {
        GenerationResult result = generation.complete(PromptCall.of("test/structured", Map.of("question", "why"),
                CallContext.of("test.structured")));

        assertThat(result.structuredJson()).isEqualTo("{\"answer\":\"why\"}");
        // the stub accepts every effort level; the request is recorded unchanged
        assertThat(row(result.callId()).get("parameters").toString()).contains("\"effort\": \"max\"");
    }

    @Test
    void invalidStructuredOutputIsAnErrorRowAndAnException() {
        assertThatThrownBy(() -> generation.complete(PromptCall.of("test/badjson", Map.of(),
                CallContext.of("test.badjson")))).isInstanceOf(ModelException.class).extracting("code")
                .isEqualTo("MODEL_OUTPUT_INVALID");

        assertThat(jdbc.sql("SELECT count(*) FROM llm_call WHERE purpose = 'test.badjson' AND status = 'ERROR'")
                .query(Long.class).single()).isEqualTo(1L);
    }

    @Test
    void aFailingVendorCallLeavesAnErrorRow() {
        assertThatThrownBy(() -> generation.complete(PromptCall.of("test/orphan", Map.of(),
                CallContext.of("test.orphan")))).isInstanceOf(ModelException.class).extracting("code")
                .isEqualTo("STUB_RESPONDER_MISSING");

        Map<String, Object> row = jdbc.sql("SELECT * FROM llm_call WHERE purpose = 'test.orphan'").query()
                .singleRow();
        assertThat(row).containsEntry("status", "ERROR");
        assertThat((String) row.get("error")).contains("test/orphan");
    }

    @Test
    void stubEmbeddingsHaveTheSizeOfTheRequestedModel() {
        EmbeddingGateway.Result large = embeddings.embed(new EmbeddingGateway.Call("openai", "text-embedding-3-large",
                List.of("x"), EmbeddingGateway.Purpose.QUERY, CallContext.of("test.dims")));

        assertThat(large.dimensions()).isEqualTo(3072);
        assertThat(large.vectors().get(0)).hasSize(3072);
    }

    @Test
    void answerThatViolatesTheSchemaIsRejectedButItsResponseIsKept() {
        assertThatThrownBy(() -> generation.complete(PromptCall.of("test/wrongshape", Map.of(),
                CallContext.of("test.wrongshape")))).isInstanceOf(ModelException.class).extracting("code")
                .isEqualTo("MODEL_OUTPUT_INVALID");

        Map<String, Object> row = jdbc.sql("SELECT * FROM llm_call WHERE purpose = 'test.wrongshape'").query()
                .singleRow();
        assertThat(row).containsEntry("status", "ERROR").containsEntry("response_text", "{\"answer\":5}");
        assertThat((String) row.get("error")).startsWith("MODEL_OUTPUT_INVALID");
    }

    private Map<String, Object> failureRow(String purpose) {
        return jdbc.sql("SELECT * FROM llm_call WHERE purpose = :p").param("p", purpose).query().singleRow();
    }

    @Test
    void everyFailureBeforeTheVendorStillLeavesAnErrorRow() {
        record Case(String purpose, PromptCall call, String code) {
        }
        List<Case> cases = List.of(
                new Case("fail.notfound", PromptCall.of("test/nonexistent", Map.of(), CallContext.of("fail.notfound")),
                        "PROMPT_NOT_FOUND"),
                new Case("fail.invalid", PromptCall.of("test/broken", Map.of(), CallContext.of("fail.invalid")),
                        "PROMPT_INVALID"),
                new Case("fail.role", PromptCall.of("test/embeddings", Map.of(), CallContext.of("fail.role")),
                        "PROMPT_WRONG_ROLE"),
                new Case("fail.vars", PromptCall.of("test/echo", Map.of("other", "x"), CallContext.of("fail.vars")),
                        "PROMPT_VARIABLES_MISMATCH"),
                new Case("fail.render", PromptCall.of("test/render", Map.of("word", "x"), CallContext.of("fail.render")),
                        "PROMPT_RENDER_FAILED"),
                new Case("fail.vendor", PromptCall.of("test/echo", Map.of("text", "x"), CallContext.of("fail.vendor"))
                        .withOverrides(ModelOverride.model("nonesuch", "m")), "MODEL_VENDOR_UNKNOWN"));

        for (Case c : cases) {
            assertThatThrownBy(() -> generation.complete(c.call())).as(c.purpose()).isInstanceOf(ModelException.class)
                    .extracting("code").isEqualTo(c.code());
            Map<String, Object> row = failureRow(c.purpose());
            assertThat(row).as(c.purpose()).containsEntry("status", "ERROR").containsEntry("role", "generation");
            assertThat((String) row.get("error")).as(c.purpose()).startsWith(c.code());
            assertThat(row.get("request").toString()).as(c.purpose()).contains(c.call().promptId());
        }
        // the row of a prompt that was found names the prompt and its revision
        Map<String, Object> vars = failureRow("fail.vars");
        assertThat(vars).containsEntry("prompt_id", "test/echo");
        assertThat(vars.get("prompt_revision_id")).isNotNull();
    }

    @Test
    void embeddingFailuresBeforeTheVendorLeaveAnErrorRowToo() {
        assertThatThrownBy(() -> embeddings.embed(new EmbeddingGateway.Call("nonesuch", "m", List.of("a", "b"),
                EmbeddingGateway.Purpose.DOCUMENT, CallContext.of("fail.embed")))).isInstanceOf(ModelException.class)
                .extracting("code").isEqualTo("MODEL_VENDOR_UNKNOWN");

        Map<String, Object> row = failureRow("fail.embed");
        assertThat(row).containsEntry("status", "ERROR").containsEntry("role", "embeddings")
                .containsEntry("mode", "EMBEDDING");
        assertThat(row.get("request").toString()).contains("\"a\"").contains("\"b\"");
    }

    @Test
    void variablesMustMatchTheDeclaration() {
        assertThatThrownBy(() -> generation.complete(PromptCall.of("test/echo", Map.of("other", "x"),
                CallContext.of("test.vars")))).isInstanceOf(ModelException.class).extracting("code")
                .isEqualTo("PROMPT_VARIABLES_MISMATCH");
    }

    @Test
    void withToolsLetsTheStubCallTheToolHandler() {
        GenerationTool tool = new GenerationTool("search", "search", "{\"type\":\"object\"}", args -> "found " + args);

        GenerationResult result = generation.withTools(PromptCall.of("test/tools", Map.of(),
                CallContext.of("test.tools")), List.of(tool), 3);

        assertThat(result.text()).isEqualTo("found {\"q\":\"x\"}");
        assertThat(row(result.callId()).get("request").toString()).contains("search");
    }

    @Test
    void aToolNeverReceivesU0000InItsArguments() {
        GenerationTool tool = new GenerationTool("search", "search", "{\"type\":\"object\"}", args -> "got " + args);

        GenerationResult result = generation.withTools(PromptCall.of("test/nultools", Map.of(),
                CallContext.of("test.nultools")), List.of(tool), 3);

        assertThat(result.text()).isEqualTo("got {\"q\":\"xy\"}");
    }

    @Test
    void aStreamedDeltaNeverCarriesU0000ButTheLogKeepsTheVendorText() {
        List<String> deltas = new ArrayList<>();

        GenerationResult result = generation.stream(PromptCall.of("test/echo",
                Map.of("text", "one\0 two three"), CallContext.of("test.streamnul")), deltas::add);

        assertThat(String.join("", deltas)).isEqualTo("one two three");
        assertThat(result.text()).isEqualTo("one two three");
        assertThat(row(result.callId())).containsEntry("mode", "STREAM");
    }

    @Test
    void embedWritesOneEmbeddingRowWithTokensButNotTheVectors() {
        UUID trace = TraceContext.newTraceId();

        EmbeddingGateway.Result result = TraceContext.run(trace, () -> embeddings.embed(EmbeddingGateway.Call.of(
                List.of("domain driven design", "bounded context"), EmbeddingGateway.Purpose.DOCUMENT,
                CallContext.of("test.embed"))));

        assertThat(result.vectors()).hasSize(2);
        assertThat(result.dimensions()).isEqualTo(1024); // the stub follows the size of the requested model
        Map<String, Object> row = row(result.callId());
        assertThat(row).containsEntry("mode", "EMBEDDING").containsEntry("role", "embeddings")
                .containsEntry("trace_id", trace).containsEntry("vendor", "stub");
        assertThat((Integer) row.get("input_tokens")).isPositive();
        assertThat(row.get("request").toString()).contains("\"inputCount\": 2").contains("bounded context")
                .doesNotContain("0.0");
        assertThat(row.get("response_text")).isNull();
    }

    @Test
    void stubEmbeddingsPlaceSimilarTextsCloser() {
        EmbeddingGateway.Result r = embeddings.embed(EmbeddingGateway.Call.of(
                List.of("aggregate boundaries in domain driven design", "domain driven design aggregate rules",
                        "baking sourdough bread at home"),
                EmbeddingGateway.Purpose.DOCUMENT, CallContext.of("test.similar")));

        assertThat(cosine(r.vectors().get(0), r.vectors().get(1)))
                .isGreaterThan(cosine(r.vectors().get(0), r.vectors().get(2)));
    }

    @Test
    void stubBatchRecordsOneRowPerRequestAndMatchesResultsByKey() {
        UUID book = com.personallibrary.retrieval.SeededPassages.book(template);
        var owner = new BatchGateway.Owner(book, "TEST_STAGE", TraceContext.newTraceId());
        List<UUID> ids = batches.submit(owner, List.of(
                new BatchGateway.GenerationWork("b", PromptCall.of("test/echo", Map.of("text", "second"),
                        CallContext.of("test.batch"))),
                new BatchGateway.GenerationWork("a", PromptCall.of("test/echo", Map.of("text", "first"),
                        CallContext.of("test.batch"))),
                new BatchGateway.GenerationWork("c", PromptCall.of("test/orphan", Map.of(),
                        CallContext.of("test.batch")))));
        assertThat(ids).hasSize(1);
        assertThat(batches.hasUnsettled(book, "TEST_STAGE")).isTrue();
        assertThat(jdbc.sql("SELECT status FROM llm_call WHERE model_batch_id = :id AND mode = 'BATCH'")
                .param("id", ids.get(0)).query(String.class).list()).containsOnly("SUBMITTED");

        // the request is the vendor's own payload of that request, one per row
        var logged = jdbc.sql("SELECT request::text FROM llm_call WHERE model_batch_id = :id AND batch_custom_id LIKE '%\\_1'")
                .param("id", ids.get(0)).query(String.class).single();
        var request = tools.jackson.databind.json.JsonMapper.builder().build().readTree(logged);
        assertThat(request.path("vendorRequests")).hasSize(1);
        assertThat(request.path("vendorRequests").path(0).path("custom_id").asString()).endsWith("_1");

        batches.pollDue();

        assertThat(batches.hasUnsettled(book, "TEST_STAGE")).isFalse();
        // the response keeps the vendor's per-request result next to the mapped fields
        var response = tools.jackson.databind.json.JsonMapper.builder().build().readTree(jdbc.sql(
                "SELECT response::text FROM llm_call WHERE model_batch_id = :id AND status = 'SUCCEEDED' LIMIT 1")
                .param("id", ids.get(0)).query(String.class).single());
        assertThat(response.path("exchanges")).hasSize(1);
        assertThat(response.path("exchanges").path(0).path("status").asInt()).isEqualTo(200);
        assertThat(response.path("exchanges").path(0).has("body")).isTrue();
        assertThat(response.path("batchId").asString()).isEqualTo(ids.get(0).toString());
        var items = batches.settled(book, "TEST_STAGE").get(0).items();
        assertThat(items).filteredOn(i -> i.key().equals("a")).singleElement().satisfies(i -> {
            assertThat(i.status()).isEqualTo(BatchGateway.ItemStatus.SUCCEEDED);
            assertThat(i.generation().text()).isEqualTo("first");
        });
        assertThat(items).filteredOn(i -> i.key().equals("c")).singleElement()
                .satisfies(i -> assertThat(i.status()).isEqualTo(BatchGateway.ItemStatus.ERRORED));
        assertThat(jdbc.sql("SELECT batch_custom_id FROM llm_call WHERE model_batch_id = :id AND status = 'SUCCEEDED'"
                + " ORDER BY batch_custom_id").param("id", ids.get(0)).query(String.class).list()).hasSize(2);
        assertThat(jdbc.sql("SELECT count(*) FROM llm_call WHERE model_batch_id = :id AND mode = 'BATCH'"
                + " AND status = 'ERROR' AND error LIKE '%STUB_RESPONDER_MISSING%'")
                .param("id", ids.get(0)).query(Long.class).single()).isEqualTo(1L);
    }

    @Test
    void aSubmitThatReturnsAfterItsRowWasGivenUpIsCancelledAtTheVendor() {
        UUID book = com.personallibrary.retrieval.SeededPassages.book(template);
        var owner = new BatchGateway.Owner(book, "TEST_STAGE", TraceContext.newTraceId());
        java.util.concurrent.atomic.AtomicReference<String> duringSubmit = new java.util.concurrent.atomic.AtomicReference<>();
        stub.hold().onSubmit(() -> {
            batches.pollDue(); // the poller runs while the submit call is in flight in this process: it leaves the row alone
            duringSubmit.set(jdbc.sql("SELECT status FROM model_batch WHERE book_id = :b").param("b", book)
                    .query(String.class).single());
            // meanwhile another process gave the row up (a reconciliation that did not find the batch yet)
            jdbc.sql("UPDATE model_batch SET status = 'LOST', settled_at = now() WHERE book_id = :b").param("b", book)
                    .update();
        });

        List<UUID> ids = batches.submit(owner, List.of(new BatchGateway.GenerationWork("a", PromptCall.of("test/echo",
                Map.of("text", "first"), CallContext.of("test.batch")))));

        assertThat(duringSubmit.get()).isEqualTo("PREPARED");
        assertThat(stub.cancelledBatches()).hasSize(1); // the late vendor batch is not left running and billing
        assertThat(jdbc.sql("SELECT status FROM model_batch WHERE id = :id").param("id", ids.get(0))
                .query(String.class).single()).isEqualTo("CANCEL_PENDING");
        batches.pollDue();
        assertThat(jdbc.sql("SELECT status FROM model_batch WHERE id = :id").param("id", ids.get(0))
                .query(String.class).single()).isEqualTo("CANCELLED");
    }

    private static double cosine(float[] a, float[] b) {
        double dot = 0;
        for (int i = 0; i < a.length; i++) {
            dot += a[i] * b[i];
        }
        return dot;
    }
}
