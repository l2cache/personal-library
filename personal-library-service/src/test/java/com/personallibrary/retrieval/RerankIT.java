package com.personallibrary.retrieval;

import static com.personallibrary.retrieval.RetrievalLibrary.sec;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BiFunction;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;

import com.personallibrary.AbstractIntegrationTest;
import com.personallibrary.LibraryFixture;
import com.personallibrary.catalog.IndexingProgress;
import com.personallibrary.model.EmbeddingGateway;
import com.personallibrary.model.StubReranker;
import com.personallibrary.processing.EmbeddingSpaces;
import com.personallibrary.processing.SectionTree.Kind;
import com.personallibrary.retrieval.RetrievalResult.Note;

import tools.jackson.databind.ObjectMapper;

/**
 * The reranker inside the real retriever, with the stub reranker scripted to return a known permutation: the order of the
 * result follows the scores, the scope and the excluded section kinds are respected before anything is sent, the call is
 * logged, a failed call leaves the fused order and says so, and a search that switches it off makes no call.
 */
@AutoConfigureMockMvc
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@Import(RerankIT.Scripted.class)
@org.springframework.test.context.TestPropertySource(properties = "personal-library.retrieval.rerank.pause=0s")
class RerankIT extends AbstractIntegrationTest {

    /** The one {@link StubReranker} bean of this test's context: scripted by the test, the order given otherwise. */
    static final class ScriptedReranker implements StubReranker {
        volatile BiFunction<String, List<String>, double[]> script;
        final List<List<String>> seen = new CopyOnWriteArrayList<>();

        @Override
        public double[] score(String query, List<String> documents) {
            seen.add(List.copyOf(documents));
            return script == null ? null : script.apply(query, documents);
        }
    }

    @TestConfiguration
    static class Scripted {
        @Bean
        ScriptedReranker scriptedReranker() {
            return new ScriptedReranker();
        }
    }

    @Autowired
    MockMvc mvc;
    @Autowired
    ObjectMapper json;
    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    EmbeddingGateway embeddings;
    @Autowired
    EmbeddingSpaces spaces;
    @Autowired
    IndexingProgress progress;
    @Autowired
    PassageRetriever retriever;
    @Autowired
    ScriptedReranker reranker;

    String u = String.valueOf(System.nanoTime());
    UUID inside;
    UUID outside;

    static final String TOPIC = "The aggregate root guards the consistency boundary";

    @BeforeAll
    void seed() throws Exception {
        LibraryFixture lib = new LibraryFixture(mvc, json);
        RetrievalLibrary seeder = new RetrievalLibrary(jdbc, embeddings, spaces, progress);
        inside = lib.upload("Rerank Inside " + u, List.of("Rita Rank"), List.of());
        outside = lib.upload("Rerank Outside " + u, List.of("Otto Out"), List.of());
        List<String> chunks = new ArrayList<>();
        for (int i = 0; i < 8; i++) {
            chunks.add(TOPIC + " in variant " + i + " marker" + i + " of the inside book.");
        }
        seeder.seed(inside, 1, false, true, List.of(
                sec("Modelling", Kind.CHAPTER, -1, chunks.toArray(String[]::new)),
                sec("Bibliography", Kind.BIBLIOGRAPHY, -1, TOPIC + " bibliographyentry listed for reference only")));
        seeder.seed(outside, 1, false, true, List.of(sec("Elsewhere", Kind.CHAPTER, -1,
                TOPIC + " in the outside book marker99.")));
    }

    @AfterEach
    void reset() {
        reranker.script = null;
        reranker.seen.clear();
    }

    private RetrievalResult search(String settings) {
        return retriever.retrieve(new PassageRetriever.Request(TOPIC, new SourceScope.OneBook(inside),
                RetrievalSettings.fromJson(settings)));
    }

    private int rerankCalls(RetrievalResult r) {
        return jdbc.queryForObject("SELECT count(*) FROM llm_call WHERE purpose = 'SEARCH_RERANK' AND trace_id = ?",
                Integer.class, r.stats().traceId());
    }

    private static List<String> markers(RetrievalResult r) {
        return r.passages().stream().map(p -> p.text().replaceAll(".*(marker\\d+).*", "$1")).toList();
    }

    @Test
    void theResultFollowsTheScoresOfTheReranker() {
        List<String> fused = markers(search("{\"limit\":8,\"neighbours\":0,\"rerank\":false}"));
        assertThat(fused).hasSize(8);

        // a known permutation: the reverse of the order the reranker is given
        reranker.script = (q, docs) -> {
            double[] scores = new double[docs.size()];
            for (int i = 0; i < scores.length; i++) {
                scores[i] = i / 100.0;
            }
            return scores;
        };
        RetrievalResult reranked = search("{\"limit\":8,\"neighbours\":0}");

        List<String> given = reranker.seen.get(0).stream().map(d -> d.replaceAll(".*(marker\\d+).*", "$1")).toList();
        assertThat(given).hasSize(8).doesNotContainAnyElementsOf(List.of("marker99"));
        List<String> expected = new ArrayList<>(given);
        Collections.reverse(expected);
        assertThat(markers(reranked)).containsExactlyElementsOf(expected);
        assertThat(reranked.rerank().applied()).isTrue();
        assertThat(reranked.rerank().candidates()).isEqualTo(8);
        assertThat(reranked.passages()).extracting(FoundPassage::score).isSortedAccordingTo(Collections.reverseOrder());
        assertThat(reranked.notes()).doesNotContain(Note.RERANKER_UNAVAILABLE);
    }

    @Test
    void theCallIsLoggedWithItsPurposeAndTokens() {
        RetrievalResult result = search("{\"limit\":5,\"neighbours\":0}");

        assertThat(rerankCalls(result)).isEqualTo(1);
        var row = jdbc.queryForMap("SELECT role, mode, vendor_requested, model_requested, status, input_tokens "
                + "FROM llm_call WHERE id = ?", result.rerank().callId());
        assertThat(row.get("role")).isEqualTo("reranking");
        assertThat(row.get("mode")).isEqualTo("RERANK");
        assertThat(row.get("vendor_requested")).isEqualTo("voyage");
        assertThat(row.get("model_requested")).isEqualTo("rerank-2.5");
        assertThat(row.get("status")).isEqualTo("SUCCEEDED");
        assertThat((Integer) row.get("input_tokens")).isPositive();
        // the passages are not copied into the log: each document is its length, hash and chunk id
        var request = jdbc.queryForMap("SELECT request->'documents'->0->>'ref' AS ref, request->'documents'->0->>'sha256' AS sha, "
                + "request->'vendorRequests'->0->'documents'->0->>'ref' AS vendor_ref, request->>'query' AS query "
                + "FROM llm_call WHERE id = ?", result.rerank().callId());
        assertThat(request.get("ref")).isNotNull();
        assertThat(request.get("sha")).isNotNull();
        assertThat(request.get("vendor_ref")).isEqualTo(request.get("ref"));
        assertThat(request.get("query")).isEqualTo(TOPIC);
        assertThat(jdbc.queryForObject("SELECT request::text FROM llm_call WHERE id = ?", String.class,
                result.rerank().callId())).doesNotContain("of the inside book");
    }

    @Test
    void theScopeAndTheExcludedKindsAreRespectedBeforeAnythingIsSent() {
        search("{\"limit\":10,\"candidates\":200,\"neighbours\":0}");

        assertThat(reranker.seen).hasSize(1);
        assertThat(reranker.seen.get(0)).noneMatch(d -> d.contains("marker99")).noneMatch(d -> d.contains("bibliographyentry"));
        assertThat(reranker.seen.get(0)).hasSize(8);

        reranker.seen.clear();
        RetrievalResult withBibliography = search("{\"limit\":10,\"candidates\":200,\"neighbours\":0,"
                + "\"includeBibliography\":true}");
        assertThat(reranker.seen.get(0)).anyMatch(d -> d.contains("bibliographyentry"));
        assertThat(withBibliography.passages()).allMatch(p -> p.book().id().equals(inside));
    }

    @Test
    void aFailedCallLeavesTheFusedOrderAndSaysSo() {
        List<String> fused = markers(search("{\"limit\":8,\"neighbours\":0,\"rerank\":false}"));
        reranker.script = (q, docs) -> {
            throw new IllegalStateException("the reranker is down");
        };

        RetrievalResult result = search("{\"limit\":8,\"neighbours\":0}");

        assertThat(markers(result)).containsExactlyElementsOf(fused);
        assertThat(result.rerank().requested()).isTrue();
        assertThat(result.rerank().applied()).isFalse();
        assertThat(result.rerank().reason()).isNotBlank();
        assertThat(result.notes()).contains(Note.RERANKER_UNAVAILABLE);
        assertThat(jdbc.queryForObject("SELECT status FROM llm_call WHERE purpose = 'SEARCH_RERANK' AND trace_id = ?",
                String.class, result.stats().traceId())).isEqualTo("ERROR");
    }

    @Test
    void switchedOffMeansNoCallAndNoRow() {
        RetrievalResult result = search("{\"limit\":8,\"neighbours\":0,\"rerank\":false}");

        assertThat(reranker.seen).isEmpty();
        assertThat(rerankCalls(result)).isZero();
        assertThat(result.rerank().requested()).isFalse();
        assertThat(result.notes()).doesNotContain(Note.RERANKER_UNAVAILABLE);
    }
}
