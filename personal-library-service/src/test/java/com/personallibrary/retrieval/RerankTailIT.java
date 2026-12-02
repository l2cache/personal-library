package com.personallibrary.retrieval;

import static com.personallibrary.retrieval.RetrievalLibrary.sec;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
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
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import com.personallibrary.AbstractIntegrationTest;
import com.personallibrary.LibraryFixture;
import com.personallibrary.catalog.IndexingProgress;
import com.personallibrary.model.EmbeddingGateway;
import com.personallibrary.model.StubReranker;
import com.personallibrary.processing.EmbeddingSpaces;
import com.personallibrary.processing.SectionTree.Kind;

import tools.jackson.databind.ObjectMapper;

/**
 * The pool holds more passages than the reranker takes ({@code rerank.candidates} 5): the reranked ones come first, in the
 * order of their scores, and the rest follows in the fused order, whatever scale the scores are on.
 */
@AutoConfigureMockMvc
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@Import(RerankTailIT.Scripted.class)
@TestPropertySource(properties = {"personal-library.retrieval.rerank.candidates=5",
        "personal-library.retrieval.rerank.pause=0s"})
class RerankTailIT extends AbstractIntegrationTest {

    static final class ScriptedReranker implements StubReranker {
        volatile BiFunction<String, List<String>, double[]> script;
        final List<List<String>> seen = new java.util.concurrent.CopyOnWriteArrayList<>();

        @Override
        public double[] score(String query, List<String> documents) {
            seen.add(List.copyOf(documents));
            return script == null ? null : script.apply(query, documents);
        }
    }

    @TestConfiguration
    static class Scripted {
        @Bean
        ScriptedReranker scriptedTailReranker() {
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

    UUID book;

    static final String TOPIC = "The aggregate root guards the consistency boundary";

    @BeforeAll
    void seed() throws Exception {
        LibraryFixture lib = new LibraryFixture(mvc, json);
        RetrievalLibrary seeder = new RetrievalLibrary(jdbc, embeddings, spaces, progress);
        book = lib.upload("Rerank Tail " + System.nanoTime(), List.of("Tina Tail"), List.of());
        List<String> chunks = new ArrayList<>();
        for (int i = 0; i < 20; i++) {
            chunks.add(TOPIC + " in variant " + i + " tail" + i + " of the long book.");
        }
        seeder.seed(book, 1, false, true, List.of(sec("Everything", Kind.CHAPTER, -1, chunks.toArray(String[]::new))));
    }

    @AfterEach
    void reset() {
        reranker.script = null;
        reranker.seen.clear();
    }

    private RetrievalResult search(String settings) {
        return retriever.retrieve(new PassageRetriever.Request(TOPIC, new SourceScope.OneBook(book),
                RetrievalSettings.fromJson(settings)));
    }

    private static List<String> markers(List<String> texts) {
        return texts.stream().map(d -> d.replaceAll(".*(tail\\d+).*", "$1")).toList();
    }

    @Test
    void passagesBeyondTheRerankedCandidatesFollowThemInTheFusedOrderEvenWhenTheirScoresAreHigher() {
        List<String> fused = markers(search("{\"limit\":10,\"candidates\":100,\"neighbours\":0,\"rerank\":false}")
                .passages().stream().map(FoundPassage::text).toList());
        assertThat(fused).hasSize(10);

        // scores far below the fused scores of the passages beyond the candidates (about 0.03): sorted by score, the
        // tail would come first
        reranker.script = (q, docs) -> {
            double[] scores = new double[docs.size()];
            for (int i = 0; i < scores.length; i++) {
                scores[i] = 0.0001 * (i + 1);
            }
            return scores;
        };
        RetrievalResult result = search("{\"limit\":10,\"candidates\":100,\"neighbours\":0}");

        assertThat(reranker.seen.get(0)).hasSize(5);
        List<String> expected = new ArrayList<>(fused.subList(0, 5));
        java.util.Collections.reverse(expected);
        expected.addAll(fused.subList(5, 10));
        assertThat(markers(result.passages().stream().map(FoundPassage::text).toList()))
                .containsExactlyElementsOf(expected);
        assertThat(result.passages()).extracting(FoundPassage::rank).containsExactly(1, 2, 3, 4, 5, 6, 7, 8, 9, 10);
        assertThat(result.rerank().candidates()).isEqualTo(5);
        assertThat(result.rerank().applied()).isTrue();
    }
}
