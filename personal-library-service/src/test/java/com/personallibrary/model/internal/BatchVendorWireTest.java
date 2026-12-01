package com.personallibrary.model.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.personallibrary.model.Effort;
import com.personallibrary.model.EmbeddingGateway;
import com.personallibrary.model.ModelException;
import com.personallibrary.model.decision.MockVendorServer;
import com.personallibrary.model.decision.MockVendorServer.Reply;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The wire formats of the three vendor batch APIs against a local server: what is sent (shape, headers, markers) and how
 * the answers are read. No key and no network are needed. Documented at platform.claude.com/docs/en/build-with-claude/
 * batch-processing, developers.openai.com/api/docs/guides/batch and docs.voyageai.com/docs/batch-inference.
 */
class BatchVendorWireTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private final MockVendorServer server = new MockVendorServer();

    @AfterEach
    void stop() {
        server.close();
    }

    private static GenerationVendor.Request generation() {
        return new GenerationVendor.Request("processing/toc-parse", Map.of(), "claude-haiku-5-5", "You extract.",
                "The contents", 16000, Effort.LOW, null, "{\"type\":\"object\",\"properties\":{}}", List.of(), 0);
    }

    // ------------------------------------------------------------------------------------------ Anthropic

    @Test
    void anthropicSubmitsRequestsWithCustomIdsAndTheKeyHeaders() {
        server.respondWith(r -> Reply.json("{\"id\":\"msgbatch_1\",\"created_at\":\"2026-11-28T10:00:00Z\","
                + "\"expires_at\":\"2026-11-29T10:00:00Z\",\"processing_status\":\"in_progress\"}"));
        AnthropicBatchVendor vendor = new AnthropicBatchVendor("k-test", server.baseUrl(), Duration.ofSeconds(5),
                "2023-06-01");
        UUID marker = UUID.randomUUID();

        BatchVendor.Created created = vendor.submit(marker, false, "claude-haiku-5-5",
                List.of(BatchVendor.Spec.of(marker + "_0", generation())));

        assertThat(created.vendorBatchId()).isEqualTo("msgbatch_1");
        assertThat(created.expiresAt()).isEqualTo(Instant.parse("2026-11-29T10:00:00Z"));
        var request = server.requests().get(0);
        assertThat(request.method()).isEqualTo("POST");
        assertThat(request.path()).isEqualTo("/v1/messages/batches");
        assertThat(request.header("x-api-key")).isEqualTo("k-test");
        assertThat(request.header("anthropic-version")).isEqualTo("2023-06-01");
        JsonNode body = JSON.readTree(request.body());
        JsonNode first = body.path("requests").path(0);
        assertThat(first.path("custom_id").asString()).isEqualTo(marker + "_0").hasSizeLessThanOrEqualTo(64)
                .matches("[A-Za-z0-9_-]{1,64}");
        JsonNode params = first.path("params");
        assertThat(params.path("model").asString()).isEqualTo("claude-haiku-5-5");
        assertThat(params.path("max_tokens").asInt()).isEqualTo(16000);
        assertThat(params.path("system").asString()).isEqualTo("You extract.");
        assertThat(params.path("messages").path(0).path("content").asString()).isEqualTo("The contents");
        assertThat(params.path("output_config").path("effort").asString()).isEqualTo("low");
        assertThat(params.path("output_config").path("format").path("type").asString()).isEqualTo("json_schema");
    }

    @Test
    void anthropicReadsStatusAndEveryResultTypeByCustomId() {
        server.respondWith(r -> r.path().endsWith("/results")
                ? Reply.json("""
                        {"custom_id":"b_1","result":{"type":"errored","error":{"type":"error","error":{"type":"overloaded_error","message":"busy"}}}}
                        {"custom_id":"b_0","result":{"type":"succeeded","message":{"model":"claude-haiku-5-5-20260101","content":[{"type":"text","text":"{\\"entries\\":[]}"}],"stop_reason":"end_turn","usage":{"input_tokens":11,"output_tokens":7}}}}
                        {"custom_id":"b_2","result":{"type":"expired"}}
                        {"custom_id":"b_3","result":{"type":"canceled"}}
                        """)
                : Reply.json("{\"id\":\"msgbatch_1\",\"processing_status\":\"ended\",\"expires_at\":\"2026-11-29T10:00:00Z\","
                        + "\"request_counts\":{\"processing\":0,\"succeeded\":1,\"errored\":1,\"canceled\":1,\"expired\":1}}"));
        AnthropicBatchVendor vendor = new AnthropicBatchVendor("k", server.baseUrl(), Duration.ofSeconds(5), "2023-06-01");

        BatchVendor.Status status = vendor.status("msgbatch_1");
        List<BatchVendor.Result> results = vendor.results("msgbatch_1", false);

        assertThat(status.state()).isEqualTo(BatchVendor.State.ENDED);
        assertThat(status.total()).isEqualTo(4);
        assertThat(status.done()).isEqualTo(1);
        assertThat(results).extracting(BatchVendor.Result::customId).containsExactly("b_1", "b_0", "b_2", "b_3");
        BatchVendor.Result ok = results.get(1);
        assertThat(ok.outcome()).isEqualTo(BatchVendor.Outcome.SUCCEEDED);
        assertThat(ok.text()).isEqualTo("{\"entries\":[]}");
        assertThat(ok.finishReason()).isEqualTo("end_turn");
        assertThat(ok.usage().input()).isEqualTo(11);
        assertThat(ok.usage().output()).isEqualTo(7);
        assertThat(results.get(0).outcome()).isEqualTo(BatchVendor.Outcome.ERRORED);
        assertThat(results.get(0).error()).isEqualTo("busy");
        assertThat(results.get(2).outcome()).isEqualTo(BatchVendor.Outcome.EXPIRED);
        assertThat(results.get(3).outcome()).isEqualTo(BatchVendor.Outcome.CANCELED);
    }

    @Test
    void anthropicFindsALostSubmitThroughTheCustomIdsOfEndedBatches() {
        UUID marker = UUID.randomUUID();
        server.respondWith(r -> {
            if (r.path().equals("/v1/messages/batches")) {
                return Reply.json("{\"data\":[{\"id\":\"msgbatch_new\",\"created_at\":\"2026-11-28T10:00:00Z\"},"
                        + "{\"id\":\"msgbatch_old\",\"created_at\":\"2026-11-20T10:00:00Z\"}],\"has_more\":true,\"last_id\":\"msgbatch_old\"}");
            }
            if (r.path().endsWith("/results")) {
                return Reply.json("{\"custom_id\":\"" + marker + "_0\",\"result\":{\"type\":\"expired\"}}\n");
            }
            return Reply.json("{\"id\":\"msgbatch_new\",\"processing_status\":\"ended\",\"request_counts\":{}}");
        });
        AnthropicBatchVendor vendor = new AnthropicBatchVendor("k", server.baseUrl(), Duration.ofSeconds(5), "2023-06-01");

        List<BatchVendor.Candidate> found = vendor.find(marker, Instant.parse("2026-11-28T09:00:00Z"));

        assertThat(found).extracting(BatchVendor.Candidate::vendorBatchId).containsExactly("msgbatch_new");
        assertThat(found.get(0).attributed()).isFalse(); // Anthropic batches carry no metadata
        assertThat(vendor.carries("msgbatch_new", marker)).contains(true);
        assertThat(vendor.carries("msgbatch_new", UUID.randomUUID())).contains(false);
    }

    @Test
    void aRunningAnthropicBatchCannotYetBeAttributed() {
        server.respondWith(r -> Reply.json("{\"id\":\"x\",\"processing_status\":\"in_progress\",\"request_counts\":{}}"));
        AnthropicBatchVendor vendor = new AnthropicBatchVendor("k", server.baseUrl(), Duration.ofSeconds(5), "2023-06-01");

        assertThat(vendor.carries("x", UUID.randomUUID())).isEmpty();
    }

    // ------------------------------------------------------------------------------------- OpenAI and Voyage

    @Test
    void openAiUploadsAJsonlFileAndCreatesTheBatchWithTheMarkerInItsMetadata() {
        server.respondWith(r -> r.path().equals("/v1/files") ? Reply.json("{\"id\":\"file-in\"}")
                : Reply.json("{\"id\":\"batch_1\",\"created_at\":1796000000,\"expires_at\":1796086400}"));
        FileBatchVendor vendor = new FileBatchVendor(FileBatchVendor.OPENAI, "sk-test", server.baseUrl(),
                Duration.ofSeconds(5));
        UUID marker = UUID.randomUUID();

        BatchVendor.Created created = vendor.submit(marker, true, "text-embedding-3-small", List.of(
                BatchVendor.Spec.of(marker + "_0", new BatchVendor.Embedding("text-embedding-3-small", 1536,
                        List.of("one", "two"), EmbeddingGateway.Purpose.DOCUMENT))));

        assertThat(created.vendorBatchId()).isEqualTo("batch_1");
        var upload = server.requests().get(0);
        assertThat(upload.header("Authorization")).isEqualTo("Bearer sk-test");
        assertThat(upload.header("Content-Type")).startsWith("multipart/form-data; boundary=");
        assertThat(upload.body()).contains("name=\"purpose\"").contains("batch").contains("\"custom_id\":\"" + marker + "_0\"")
                .contains("\"url\":\"/v1/embeddings\"").contains("\"method\":\"POST\"").contains("\"input\":[\"one\",\"two\"]")
                .contains("\"dimensions\":1536");
        JsonNode batch = JSON.readTree(server.requests().get(1).body());
        assertThat(server.requests().get(1).path()).isEqualTo("/v1/batches");
        assertThat(batch.path("input_file_id").asString()).isEqualTo("file-in");
        assertThat(batch.path("endpoint").asString()).isEqualTo("/v1/embeddings");
        assertThat(batch.path("completion_window").asString()).isEqualTo("24h");
        assertThat(batch.path("metadata").path("pl_batch").asString()).isEqualTo(marker.toString());
    }

    @Test
    void openAiChatRequestsCarryTheSchemaAndTheEffort() {
        FileBatchVendor vendor = new FileBatchVendor(FileBatchVendor.OPENAI, "k", "http://localhost:1", Duration.ofSeconds(1));
        String line = vendor.line(BatchVendor.Spec.of("c1", new GenerationVendor.Request("p", Map.of(), "gpt-5.5",
                "sys", "usr", 1000, Effort.LOW, null, "{\"type\":\"object\"}", List.of(), 0)), "c1");

        JsonNode node = JSON.readTree(line);
        assertThat(node.path("url").asString()).isEqualTo("/v1/chat/completions");
        JsonNode body = node.path("body");
        assertThat(body.path("messages").path(0).path("role").asString()).isEqualTo("system");
        assertThat(body.path("messages").path(1).path("content").asString()).isEqualTo("usr");
        assertThat(body.path("max_completion_tokens").asInt()).isEqualTo(1000);
        assertThat(body.path("reasoning_effort").asString()).isEqualTo("low");
        assertThat(body.path("response_format").path("type").asString()).isEqualTo("json_schema");
    }

    @Test
    void openAiReadsOutputAndErrorFilesByCustomIdIncludingExpiredRequests() {
        server.respondWith(r -> {
            if (r.path().equals("/v1/batches/batch_1")) {
                return Reply.json("{\"id\":\"batch_1\",\"status\":\"expired\",\"output_file_id\":\"out\","
                        + "\"error_file_id\":\"err\",\"request_counts\":{\"total\":3,\"completed\":1,\"failed\":2}}");
            }
            if (r.path().equals("/v1/files/out/content")) {
                return Reply.json("{\"id\":\"r1\",\"custom_id\":\"b_1\",\"response\":{\"status_code\":200,\"body\":"
                        + "{\"model\":\"text-embedding-3-small\",\"data\":[{\"index\":1,\"embedding\":[0.0,1.0]},"
                        + "{\"index\":0,\"embedding\":[1.0,0.0]}],\"usage\":{\"prompt_tokens\":9,\"total_tokens\":9}}},\"error\":null}\n");
            }
            return Reply.json("{\"custom_id\":\"b_0\",\"response\":null,\"error\":{\"code\":\"batch_expired\",\"message\":\"expired\"}}\n"
                    + "{\"custom_id\":\"b_2\",\"response\":{\"status_code\":400,\"body\":{\"error\":{\"code\":\"invalid\",\"message\":\"bad input\"}}},\"error\":null}\n");
        });
        FileBatchVendor vendor = new FileBatchVendor(FileBatchVendor.OPENAI, "k", server.baseUrl(), Duration.ofSeconds(5));

        BatchVendor.Status status = vendor.status("batch_1");
        List<BatchVendor.Result> results = vendor.results("batch_1", true);

        assertThat(status.state()).isEqualTo(BatchVendor.State.ENDED);
        assertThat(status.done()).isEqualTo(1);
        assertThat(status.failed()).isEqualTo(2);
        assertThat(results).extracting(BatchVendor.Result::customId).containsExactly("b_1", "b_0", "b_2");
        assertThat(results.get(0).vectors()).hasSize(2);
        assertThat(results.get(0).vectors().get(0)).containsExactly(1.0f, 0.0f); // index decides, not the position
        assertThat(results.get(0).usage().input()).isEqualTo(9);
        assertThat(results.get(1).outcome()).isEqualTo(BatchVendor.Outcome.EXPIRED);
        assertThat(results.get(2).outcome()).isEqualTo(BatchVendor.Outcome.ERRORED);
        assertThat(results.get(2).error()).isEqualTo("bad input");
    }

    @Test
    void voyageStatesTheModelOnceForTheBatchAndNotInEveryLine() {
        server.respondWith(r -> r.path().equals("/v1/files") ? Reply.json("{\"id\":\"file-v\"}")
                : Reply.json("{\"id\":\"batch_v\",\"created_at\":1796000000,\"expires_at\":1796043200}"));
        FileBatchVendor vendor = new FileBatchVendor(FileBatchVendor.VOYAGE, "pa-test", server.baseUrl(),
                Duration.ofSeconds(5));
        UUID marker = UUID.randomUUID();

        vendor.submit(marker, true, "voyage-4", List.of(BatchVendor.Spec.of(marker + "_0",
                new BatchVendor.Embedding("voyage-4", 1024, List.of("a", "b"), EmbeddingGateway.Purpose.DOCUMENT))));

        assertThat(server.requests().get(0).body()).contains("\"input\":[\"a\",\"b\"]").doesNotContain("\"model\"")
                .doesNotContain("\"url\"");
        JsonNode batch = JSON.readTree(server.requests().get(1).body());
        assertThat(batch.path("completion_window").asString()).isEqualTo("12h");
        assertThat(batch.path("request_params").path("model").asString()).isEqualTo("voyage-4");
        assertThat(batch.path("request_params").path("input_type").asString()).isEqualTo("document");
        assertThat(batch.path("request_params").path("output_dimension").asInt()).isEqualTo(1024);
        assertThat(batch.path("metadata").path("pl_batch").asString()).isEqualTo(marker.toString());
    }

    /** The documented paths, exactly: no trailing slash, no doubled prefix, no query except the list's. */
    @Test
    void theVoyageBatchLifecycleUsesExactlyTheDocumentedPaths() {
        UUID marker = UUID.randomUUID();
        server.respondWith(r -> switch (r.path()) {
            case "/v1/files" -> Reply.json("{\"id\":\"file_in\"}");
            case "/v1/batches" -> r.method().equals("POST")
                    ? Reply.json("{\"id\":\"batch_v1\",\"created_at\":1796000000,\"expires_at\":1796043200}")
                    : Reply.json("{\"data\":[{\"id\":\"batch_v1\",\"created_at\":1796000100,\"metadata\":{\"pl_batch\":\""
                            + marker + "\"}}],\"has_more\":false}");
            case "/v1/batches/batch_v1" -> Reply.json("{\"id\":\"batch_v1\",\"status\":\"completed\","
                    + "\"output_file_id\":\"file_out\",\"request_counts\":{\"total\":1,\"completed\":1,\"failed\":0},"
                    + "\"expires_at\":1796043200}");
            case "/v1/batches/batch_v1/cancel" -> Reply.json("{\"id\":\"batch_v1\",\"status\":\"cancelling\"}");
            case "/v1/files/file_out/content" -> Reply.json("{\"custom_id\":\"" + marker + "_0\",\"response\":"
                    + "{\"status_code\":200,\"body\":{\"data\":[{\"index\":0,\"embedding\":[0.5,0.25]}],"
                    + "\"model\":\"voyage-4\",\"usage\":{\"total_tokens\":3}}}}\n");
            default -> Reply.status(404, "{}");
        });
        FileBatchVendor vendor = new FileBatchVendor(FileBatchVendor.VOYAGE, "pa-test", server.baseUrl(),
                Duration.ofSeconds(5));

        BatchVendor.Created created = vendor.submit(marker, true, "voyage-4", List.of(BatchVendor.Spec.of(marker + "_0",
                new BatchVendor.Embedding("voyage-4", null, List.of("a"), EmbeddingGateway.Purpose.DOCUMENT))));
        BatchVendor.Status status = vendor.status(created.vendorBatchId());
        List<BatchVendor.Result> results = vendor.results(created.vendorBatchId(), true);
        List<BatchVendor.Candidate> found = vendor.find(marker, Instant.ofEpochSecond(1796000000));
        vendor.cancel(created.vendorBatchId());

        assertThat(status.state()).isEqualTo(BatchVendor.State.ENDED);
        assertThat(results).singleElement().satisfies(r -> {
            assertThat(r.outcome()).isEqualTo(BatchVendor.Outcome.SUCCEEDED);
            assertThat(r.vectors().get(0)).containsExactly(0.5f, 0.25f);
        });
        assertThat(found).extracting(BatchVendor.Candidate::vendorBatchId).containsExactly("batch_v1");
        assertThat(server.requests()).extracting(r -> r.method() + " " + r.path()).containsExactly(
                "POST /v1/files", "POST /v1/batches", "GET /v1/batches/batch_v1", "GET /v1/batches/batch_v1",
                "GET /v1/files/file_out/content", "GET /v1/batches", "POST /v1/batches/batch_v1/cancel");
        assertThat(server.requests()).allSatisfy(r -> assertThat(r.header("Authorization")).isEqualTo("Bearer pa-test"));
        // a request without a body states no content type
        assertThat(server.requests().stream().filter(r -> r.method().equals("GET")))
                .allSatisfy(r -> assertThat(r.header("Content-Type")).isNull());
    }

    @Test
    void aBaseUrlWithTrailingSlashesDoesNotDoubleThem() {
        server.respondWith(r -> Reply.json("{\"id\":\"b\",\"status\":\"in_progress\"}"));
        FileBatchVendor vendor = new FileBatchVendor(FileBatchVendor.VOYAGE, "k", server.baseUrl() + "//",
                Duration.ofSeconds(5));

        vendor.status("b");

        assertThat(server.requests().get(0).path()).isEqualTo("/v1/batches/b");
    }

    @Test
    void aRedirectIsReportedWithItsStatusAndTargetHostAndNeverFollowed() {
        MockVendorServer target = new MockVendorServer();
        try {
            target.respondWith(r -> Reply.json("{\"id\":\"b\",\"status\":\"completed\"}"));
            server.respondWith(r -> Reply.status(307, "", Map.of("Location", target.baseUrl() + "/v1/batches/b")));
            FileBatchVendor vendor = new FileBatchVendor(FileBatchVendor.VOYAGE, "pa-secret", server.baseUrl(),
                    Duration.ofSeconds(5));

            assertThatThrownBy(() -> vendor.status("b")).isInstanceOf(ModelException.class).satisfies(e -> {
                ModelException m = (ModelException) e;
                assertThat(m.code()).isEqualTo("VENDOR_REDIRECT_REFUSED");
                assertThat(m.getMessage()).contains("HTTP 307").contains("redirecting to http://127.0.0.1")
                        .contains("not followed").doesNotContain("pa-secret").doesNotContain("/v1/batches/b");
            });
            assertThatThrownBy(() -> vendor.cancel("b")).isInstanceOf(ModelException.class);
            assertThat(target.requests()).isEmpty(); // nothing, least of all the key, was sent there
        } finally {
            target.close();
        }
    }

    @Test
    void aDownloadRedirectGoesOnlyToHttpsOrTheSameOriginAndTheKeyStaysWithTheVendor() {
        server.respondWith(r -> switch (r.path()) {
            case "/v1/batches/b" -> Reply.json("{\"status\":\"completed\",\"output_file_id\":\"o\"}");
            case "/v1/files/o/content" -> Reply.status(307, "", Map.of("Location", "/download/o"));
            case "/download/o" -> Reply.json("{\"custom_id\":\"c\",\"response\":{\"status_code\":400,\"body\":{}}}\n");
            default -> Reply.status(404, "{}");
        });
        FileBatchVendor vendor = new FileBatchVendor(FileBatchVendor.VOYAGE, "k", server.baseUrl(), Duration.ofSeconds(5));

        assertThat(vendor.results("b", true)).singleElement().extracting(BatchVendor.Result::customId).isEqualTo("c");
        assertThat(server.requests().get(2).header("Authorization")).isEqualTo("Bearer k"); // same origin

        // a plain-http target on another origin (what Voyage answered for a wrong path) is refused
        MockVendorServer other = new MockVendorServer();
        try {
            server.respondWith(r -> r.path().equals("/v1/batches/b")
                    ? Reply.json("{\"status\":\"completed\",\"output_file_id\":\"o\"}")
                    : Reply.status(307, "", Map.of("Location", other.baseUrl() + "/x")));
            assertThatThrownBy(() -> vendor.results("b", true)).isInstanceOf(ModelException.class)
                    .satisfies(e -> assertThat(((ModelException) e).code()).isEqualTo("VENDOR_REDIRECT_REFUSED"));
            assertThat(other.requests()).isEmpty();
        } finally {
            other.close();
        }
    }

    @Test
    void aFollowedHopToAnotherOriginCarriesNoKeyAndNeitherDoesTheHopBack() {
        MockVendorServer other = new MockVendorServer();
        try {
            server.respondWith(r -> switch (r.path()) {
                case "/file" -> Reply.status(307, "", Map.of("Location", other.baseUrl() + "/signed"));
                case "/back" -> Reply.json("end");
                default -> Reply.status(404, "{}");
            });
            other.respondWith(r -> Reply.status(302, "", Map.of("Location", server.baseUrl() + "/back")));
            BatchHttp http = new BatchHttp("voyage", server.baseUrl(),
                    Map.of("Authorization", "Bearer pa-secret", "x-api-key", "pa-secret"), Duration.ofSeconds(5))
                    .allowPlainHttpHops();

            assertThat(new String(http.bytes("/file"))).isEqualTo("end");

            assertThat(server.requests().get(0).header("Authorization")).isEqualTo("Bearer pa-secret"); // the vendor
            assertThat(other.requests()).hasSize(1);
            assertThat(other.requests().get(0).header("Authorization")).isNull();
            assertThat(other.requests().get(0).header("x-api-key")).isNull();
            assertThat(server.requests().get(1).path()).isEqualTo("/back");
            assertThat(server.requests().get(1).header("Authorization")).isNull(); // back at the vendor: still none
            assertThat(server.requests().get(1).header("x-api-key")).isNull();

            // production is strict: without the test seam a plain-http hop to another origin is refused
            BatchHttp strict = new BatchHttp("voyage", server.baseUrl(), Map.of("Authorization", "Bearer k"),
                    Duration.ofSeconds(5));
            assertThatThrownBy(() -> strict.bytes("/file")).isInstanceOf(ModelException.class)
                    .satisfies(e -> assertThat(((ModelException) e).code()).isEqualTo("VENDOR_REDIRECT_REFUSED"));
            assertThat(other.requests()).hasSize(1);
        } finally {
            other.close();
        }
    }

    @Test
    void anAnswerLargerThanTheCapIsRefusedWithAClearCode() {
        server.respondWith(r -> Reply.json("x".repeat(5000)));
        BatchHttp http = new BatchHttp("voyage", server.baseUrl(), Map.of(), Duration.ofSeconds(5)).limitBody(1000);

        assertThatThrownBy(() -> http.bytes("/big")).isInstanceOf(ModelException.class).satisfies(e -> {
            assertThat(((ModelException) e).code()).isEqualTo("BATCH_RESPONSE_TOO_LARGE");
            assertThat(e.getMessage()).contains("more than").contains("not read");
        });
        assertThat(new BatchHttp("voyage", server.baseUrl(), Map.of(), Duration.ofSeconds(5)).limitBody(5000)
                .bytes("/big")).hasSize(5000); // exactly at the cap is fine
        // the cap in force never exceeds an eighth of the heap, whatever is configured
        assertThat(BatchHttp.safeCap(512L << 20, 512L << 20)).isEqualTo(64L << 20);
        assertThat(BatchHttp.safeCap(64L << 20, 4096L << 20)).isEqualTo(64L << 20);
        assertThat(BatchHttp.DEFAULT_MAX_BODY_BYTES).isEqualTo(64L << 20);
    }

    @Test
    void aRefusedRedirectCountsAsTheVendorNotTakingTheRequest() {
        assertThat(FileBatchVendor.refused(new ModelException(org.springframework.http.HttpStatus.BAD_GATEWAY,
                "VENDOR_REDIRECT_REFUSED", "x"))).isTrue();
    }

    @Test
    void aLostSubmitIsFoundThroughTheMetadataOfTheVendorsBatches() {
        UUID marker = UUID.randomUUID();
        server.respondWith(r -> Reply.json("{\"data\":[{\"id\":\"b_other\",\"created_at\":1796000100,\"metadata\":{}},"
                + "{\"id\":\"b_ours\",\"created_at\":1796000200,\"metadata\":{\"pl_batch\":\"" + marker + "\"}}],"
                + "\"has_more\":false}"));
        FileBatchVendor vendor = new FileBatchVendor(FileBatchVendor.VOYAGE, "k", server.baseUrl(), Duration.ofSeconds(5));

        List<BatchVendor.Candidate> found = vendor.find(marker, Instant.ofEpochSecond(1796000000));

        assertThat(found).singleElement().satisfies(c -> {
            assertThat(c.vendorBatchId()).isEqualTo("b_ours");
            assertThat(c.attributed()).isTrue();
        });
    }

    @Test
    void httpFailuresBecomeTheErrorCodesTheGatewayActsOn() {
        FileBatchVendor vendor = new FileBatchVendor(FileBatchVendor.OPENAI, "k", server.baseUrl(), Duration.ofSeconds(5));
        for (Object[] row : new Object[][] { { 401, "VENDOR_AUTH_FAILED" }, { 429, "VENDOR_RATE_LIMITED" },
                { 403, "VENDOR_FORBIDDEN" }, { 404, "BATCH_NOT_FOUND" }, { 400, "MODEL_REQUEST_REJECTED" }, { 503, "MODEL_CALL_FAILED" } }) {
            server.respondWith(r -> Reply.status((Integer) row[0], "{\"error\":{\"message\":\"x\"}}"));
            assertThatThrownBy(() -> vendor.status("b")).isInstanceOf(ModelException.class)
                    .satisfies(e -> assertThat(((ModelException) e).code()).isEqualTo(row[1]));
        }
    }

    // ----------------------------------------------------------------------------- vendors that refuse batches

    @Test
    void voyageWithoutBatchAccessIsAVendorRefusalThatNamesBatchAccess() {
        FileBatchVendor vendor = new FileBatchVendor(FileBatchVendor.VOYAGE, "k", server.baseUrl(), Duration.ofSeconds(5));
        UUID marker = UUID.randomUUID();
        BatchVendor.Spec spec = BatchVendor.Spec.of(marker + "_0", new BatchVendor.Embedding("voyage-4", null,
                List.of("a text"), EmbeddingGateway.Purpose.DOCUMENT));
        for (int status : new int[] { 403, 404 }) {
            // refused at the upload of the input file
            server.respondWith(r -> Reply.status(status, "{\"detail\":\"not found\"}"));
            assertThatThrownBy(() -> vendor.submit(marker, true, "voyage-4", List.of(spec)))
                    .isInstanceOf(ModelException.class).satisfies(e -> {
                        ModelException m = (ModelException) e;
                        assertThat(m.code()).isEqualTo("BATCH_NOT_AVAILABLE");
                        assertThat(m.getMessage()).isEqualTo("Voyage did not accept a batch request (HTTP " + status
                                + "). Batch embeddings may not be enabled for this account, or the key is wrong.");
                    });
            // accepted upload, refused batch creation
            server.respondWith(r -> r.path().equals("/v1/files") ? Reply.json("{\"id\":\"file_1\"}")
                    : Reply.status(status, "{}"));
            assertThatThrownBy(() -> vendor.submit(marker, true, "voyage-4", List.of(spec)))
                    .isInstanceOf(ModelException.class)
                    .satisfies(e -> assertThat(((ModelException) e).code()).isEqualTo("BATCH_NOT_AVAILABLE"));
        }
        // a rejected key (401) stays an authentication failure
        server.respondWith(r -> Reply.status(401, "{}"));
        assertThatThrownBy(() -> vendor.submit(marker, true, "voyage-4", List.of(spec)))
                .satisfies(e -> assertThat(((ModelException) e).code()).isEqualTo("VENDOR_AUTH_FAILED"));
    }

    @Test
    void anthropicAndOpenAiRefusalsOfBatchCreationAreNamedToo() {
        server.respondWith(r -> Reply.status(403, "{}"));
        AnthropicBatchVendor anthropic = new AnthropicBatchVendor("k", server.baseUrl(), Duration.ofSeconds(5), "2023-06-01");
        UUID marker = UUID.randomUUID();
        assertThatThrownBy(() -> anthropic.submit(marker, false, "m", List.of(BatchVendor.Spec.of(marker + "_0", generation()))))
                .satisfies(e -> assertThat(((ModelException) e).code()).isEqualTo("BATCH_NOT_AVAILABLE"));
        FileBatchVendor openai = new FileBatchVendor(FileBatchVendor.OPENAI, "k", server.baseUrl(), Duration.ofSeconds(5));
        assertThatThrownBy(() -> openai.submit(marker, false, "m", List.of(BatchVendor.Spec.of(marker + "_0", generation()))))
                .satisfies(e -> assertThat(((ModelException) e).getMessage())
                        .startsWith("OpenAI did not accept a batch request (HTTP 403)"));
    }

    // ---------------------------------------------------------------------------------------- attribution cost

    @Test
    void attributingAnEndedAnthropicBatchReadsOnlyTheFirstLineOfItsResults() {
        UUID marker = UUID.randomUUID();
        StringBuilder results = new StringBuilder();
        for (int i = 0; i < 2000; i++) {
            results.append("{\"custom_id\":\"").append(marker).append("_").append(i)
                    .append("\",\"result\":{\"type\":\"expired\"}}\n");
        }
        server.respondWith(r -> r.path().endsWith("/results") ? Reply.json(results.toString())
                : Reply.json("{\"id\":\"x\",\"processing_status\":\"ended\",\"request_counts\":{}}"));
        AnthropicBatchVendor vendor = new AnthropicBatchVendor("k", server.baseUrl(), Duration.ofSeconds(5), "2023-06-01");

        assertThat(vendor.carries("x", marker)).contains(true);
        assertThat(vendor.carries("x", UUID.randomUUID())).contains(false);
    }

    // --------------------------------------------------------------------------------- what the call log shows

    @Test
    void theLoggedRequestIsTheVendorsOwnPayloadPerRequest() {
        AnthropicBatchVendor anthropic = new AnthropicBatchVendor("k", server.baseUrl(), Duration.ofSeconds(5), "2023-06-01");
        FileBatchVendor openai = new FileBatchVendor(FileBatchVendor.OPENAI, "k", server.baseUrl(), Duration.ofSeconds(5));
        FileBatchVendor voyage = new FileBatchVendor(FileBatchVendor.VOYAGE, "k", server.baseUrl(), Duration.ofSeconds(5));
        BatchVendor.Spec chat = BatchVendor.Spec.of("b_0", generation());
        BatchVendor.Spec embed = BatchVendor.Spec.of("b_1", new BatchVendor.Embedding("voyage-4", null, List.of("t"),
                EmbeddingGateway.Purpose.DOCUMENT));

        JsonNode a = JSON.valueToTree(anthropic.payload(chat));
        assertThat(a.path("custom_id").asString()).isEqualTo("b_0");
        assertThat(a.path("params").path("model").asString()).isEqualTo("claude-haiku-5-5");
        JsonNode o = JSON.valueToTree(openai.payload(chat));
        assertThat(o.path("url").asString()).isEqualTo("/v1/chat/completions");
        assertThat(o.path("body").path("messages").path(0).path("role").asString()).isEqualTo("system");
        JsonNode v = JSON.valueToTree(voyage.payload(embed));
        assertThat(v.path("custom_id").asString()).isEqualTo("b_1");
        assertThat(v.path("body").path("input").path(0).asString()).isEqualTo("t");
    }

    // ----------------------------------------------------------------------------------------------- splitting

    private static final BatchVendor.Limits ANTHROPIC_LIMITS = new AnthropicBatchVendor("k", "http://x",
            Duration.ofSeconds(1), "2023-06-01").limits();
    private static final BatchVendor.Limits OPENAI_LIMITS = new FileBatchVendor(FileBatchVendor.OPENAI, "k", "http://x",
            Duration.ofSeconds(1)).limits();

    @Test
    void requestsAreCutIntoBatchesByRequestCountForAnthropicAndOpenAi() {
        for (BatchVendor.Limits limits : List.of(ANTHROPIC_LIMITS, OPENAI_LIMITS)) {
            List<Integer> requests = java.util.stream.IntStream.range(0, limits.maxRequests() * 2 + 1).boxed().toList();

            List<List<Integer>> parts = BatchService.cut(limits, requests, r -> 100, r -> 1);

            assertThat(parts).extracting(List::size).containsExactly(limits.maxRequests(), limits.maxRequests(), 1);
            assertThat(parts.stream().flatMap(List::stream).toList()).isEqualTo(requests); // order kept, nothing lost
        }
    }

    @Test
    void requestsAreCutIntoBatchesByBytesForAnthropicAndOpenAi() {
        for (BatchVendor.Limits limits : List.of(ANTHROPIC_LIMITS, OPENAI_LIMITS)) {
            long chunk = limits.maxBytes() / 3 + 1; // three do not fit in one batch
            List<Integer> requests = List.of(1, 2, 3, 4, 5);

            List<List<Integer>> parts = BatchService.cut(limits, requests, r -> chunk, r -> 1);

            assertThat(parts).extracting(List::size).containsExactly(2, 2, 1);
            // a request that is too big alone goes alone: the vendor refuses it and says why
            assertThat(BatchService.cut(limits, List.of(1, 2), r -> limits.maxBytes() + 1, r -> 1))
                    .extracting(List::size).containsExactly(1, 1);
        }
    }

    @Test
    void openAiEmbeddingInputsAreCutAtTheInputLimitToo() {
        List<List<Integer>> parts = BatchService.cut(OPENAI_LIMITS, List.of(1, 2, 3), r -> 100,
                r -> OPENAI_LIMITS.maxInputs() / 2 + 1);

        assertThat(parts).extracting(List::size).containsExactly(1, 1, 1);
    }
}
