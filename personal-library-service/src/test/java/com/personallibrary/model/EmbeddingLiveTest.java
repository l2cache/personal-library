package com.personallibrary.model;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import com.personallibrary.AbstractIntegrationTest;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;

/**
 * Real embedding vendors with a handful of short texts ({@code .\gradlew.bat liveTest}); a test skips itself when its key
 * variable is missing. Reports the dimensions and the tokens the vendor counted next to the service's own estimate.
 */
@Tag("live")
@ActiveProfiles(profiles = {}, inheritProfiles = false)
class EmbeddingLiveTest extends AbstractIntegrationTest {

    private static final List<String> TEXTS = List.of(
            "A bounded context is a boundary within which a domain model is defined and applicable.",
            "Entities are distinguished by identity, not by their attributes.",
            "Le contexte délimité protège le modèle du domaine.",
            "Why does the author prefer small aggregates?");

    @Autowired
    EmbeddingGateway embeddings;
    @Autowired
    JdbcClient jdbc;

    private void check(String vendor, String model, int dimensions) {
        EmbeddingGateway.Result documents = embeddings.embed(new EmbeddingGateway.Call(vendor, model, TEXTS,
                EmbeddingGateway.Purpose.DOCUMENT, CallContext.of("live.embed.documents")));
        EmbeddingGateway.Result query = embeddings.embed(new EmbeddingGateway.Call(vendor, model,
                List.of(TEXTS.get(3)), EmbeddingGateway.Purpose.QUERY, CallContext.of("live.embed.query")));

        assertThat(documents.model().vendor()).isEqualTo(vendor);
        assertThat(documents.model().substituted()).isFalse();
        assertThat(documents.vectors()).hasSize(TEXTS.size());
        assertThat(documents.dimensions()).isEqualTo(dimensions);
        assertThat(query.vectors().get(0)).hasSize(dimensions);
        assertThat(documents.usage().input()).isPositive();
        // the question is nearer to the passage about aggregates' neighbours than a vector is to an unrelated one: at
        // least a cosine of the question with itself as document is high
        double self = cosine(query.vectors().get(0), documents.vectors().get(3));
        assertThat(self).isGreaterThan(0.5);
        int estimate = TEXTS.stream().mapToInt(t -> estimate(t)).sum();
        var stored = jdbc.sql("SELECT status FROM llm_call WHERE id = :id").param("id", documents.callId())
                .query(String.class).single();
        assertThat(stored).isEqualTo("SUCCEEDED");
        System.out.println("LIVE embeddings " + vendor + "/" + model + ": dims=" + documents.dimensions()
                + " vendorTokens=" + documents.usage().input() + " estimatedTokens=" + estimate + " texts="
                + TEXTS.size() + " selfCosine=" + String.format(java.util.Locale.ROOT, "%.3f", self));
    }

    /** The service's estimate lives in the processing module; this copy only reports the order of magnitude. */
    private static int estimate(String text) {
        return (int) Math.ceil(text.length() / 4.0);
    }

    private static double cosine(float[] a, float[] b) {
        double dot = 0;
        double na = 0;
        double nb = 0;
        for (int i = 0; i < a.length; i++) {
            dot += a[i] * b[i];
            na += a[i] * a[i];
            nb += b[i] * b[i];
        }
        return dot / Math.sqrt(na * nb);
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "PL_VOYAGE_API_KEY", matches = ".+")
    void voyageEmbeddings() {
        check("voyage", "voyage-4", 1024);
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "PL_OPENAI_API_KEY", matches = ".+")
    void openAiEmbeddings() {
        check("openai", "text-embedding-3-small", 1536);
    }
}
