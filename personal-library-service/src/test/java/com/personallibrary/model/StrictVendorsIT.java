package com.personallibrary.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;

import com.personallibrary.AbstractIntegrationTest;

/** Strict mode: a vendor without a key is an error, never replaced; the refusal is still logged. */
@ActiveProfiles(profiles = {}, inheritProfiles = false)
@TestPropertySource(properties = {
        "personal-library.vendors.anthropic.api-key=",
        "personal-library.vendors.openai.api-key=",
        "personal-library.vendors.typesafe.api-key=",
        "personal-library.vendors.voyage.api-key=",
        "personal-library.models.strict-vendors=true" })
class StrictVendorsIT extends AbstractIntegrationTest {

    @Autowired
    GenerationGateway generation;
    @Autowired
    EmbeddingGateway embeddings;
    @Autowired
    JdbcClient jdbc;

    @Test
    void generationWithoutAKeyFailsAndIsLogged() {
        assertThatThrownBy(() -> generation.complete(PromptCall.of("system/ping", Map.of("word", "x"),
                CallContext.of("strict.generation")))).isInstanceOf(ModelException.class).extracting("code")
                .isEqualTo("MODEL_VENDOR_UNAVAILABLE");

        var row = jdbc.sql("SELECT * FROM llm_call WHERE purpose = 'strict.generation'").query().singleRow();
        assertThat(row).containsEntry("status", "ERROR").containsEntry("vendor_requested", "anthropic");
        assertThat((String) row.get("error")).contains("strict-vendors");
    }

    @Test
    void embeddingsWithoutAKeyFailAndAreLogged() {
        assertThatThrownBy(() -> embeddings.embed(EmbeddingGateway.Call.of(List.of("a"),
                EmbeddingGateway.Purpose.QUERY, CallContext.of("strict.embeddings")))).isInstanceOf(ModelException.class)
                .extracting("code").isEqualTo("MODEL_VENDOR_UNAVAILABLE");

        var row = jdbc.sql("SELECT * FROM llm_call WHERE purpose = 'strict.embeddings'").query().singleRow();
        assertThat(row).containsEntry("status", "ERROR").containsEntry("role", "embeddings");
    }
}
