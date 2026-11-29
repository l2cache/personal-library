package com.personallibrary.retrieval;

import static com.personallibrary.retrieval.RetrievalLibrary.sec;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.personallibrary.AbstractIntegrationTest;
import com.personallibrary.LibraryFixture;
import com.personallibrary.catalog.IndexingProgress;
import com.personallibrary.model.EmbeddingGateway;
import com.personallibrary.processing.EmbeddingSpaces;
import com.personallibrary.processing.SectionTree.Kind;
import tools.jackson.databind.ObjectMapper;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

/**
 * Opt-in check against the real vendors ({@code .\gradlew.bat liveTest --tests "*PassageSearchLiveTest"}): a generated
 * library of three small books is embedded by Voyage, a question is embedded by Voyage (QUERY) and the relevance decision
 * is made by TypeSafe Jev. Prints the passages and every model call with its tokens. Keys come from the process
 * environment and are never printed.
 */
@Tag("live")
@AutoConfigureMockMvc
@ActiveProfiles(profiles = {}, inheritProfiles = false)
@EnabledIfEnvironmentVariable(named = "PL_VOYAGE_API_KEY", matches = ".+")
@EnabledIfEnvironmentVariable(named = "PL_TYPESAFE_API_KEY", matches = ".+")
class PassageSearchLiveTest extends AbstractIntegrationTest {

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

    @Test
    void liveQuestionOverAGeneratedLibraryWithARelevanceDecision() throws Exception {
        String u = String.valueOf(System.nanoTime());
        LibraryFixture lib = new LibraryFixture(mvc, json);
        RetrievalLibrary seeder = new RetrievalLibrary(jdbc, embeddings, spaces, progress);
        UUID ddd = lib.upload("Domain Modelling " + u, List.of("Ann Evans"), List.of());
        UUID cook = lib.upload("Slow Cooking " + u, List.of("Carl Cook"), List.of());
        UUID garden = lib.upload("Kitchen Gardens " + u, List.of("Greta Green"), List.of());
        seeder.seed(ddd, 1, false, true, List.of(
                sec("Aggregates", Kind.CHAPTER, -1,
                        "An aggregate is a cluster of associated objects that are treated as a single unit for data changes. "
                                + "The aggregate root is the only member that outside objects may hold a reference to.",
                        "Invariants that span several objects must be enforced inside the aggregate boundary, so a "
                                + "transaction should modify only one aggregate at a time.",
                        "Repositories give access to aggregate roots and hide the storage technology from the model.")));
        seeder.seed(cook, 1, false, true, List.of(
                sec("Stews", Kind.CHAPTER, -1,
                        "Brown the meat in small batches before adding the onions, then simmer for three hours.",
                        "A good stew needs patience: low heat, a tight lid and no stirring for the first hour.")));
        seeder.seed(garden, 1, false, true, List.of(
                sec("Herbs", Kind.CHAPTER, -1,
                        "Basil grows best on a sunny windowsill and needs watering every second day.",
                        "Mint spreads quickly and is best kept in a pot of its own.")));

        RetrievalSettings settings = RetrievalSettings.fromJson("{\"relevance\":{\"enabled\":true}}");
        RetrievalResult result = retriever.retrieve(new PassageRetriever.Request(
                "How big should a transaction be when I change several related objects?",
                new SourceScope.SelectedBooks(List.of(ddd, cook, garden)), settings));

        System.out.println("LIVE outcome " + result.outcome() + " passages=" + result.passages().size()
                + " dropped=" + result.dropped().size());
        result.passages().forEach(p -> System.out.println("LIVE   passage " + p.book().title() + " | "
                + p.place().headingPath() + " | relevance=" + p.relevance() + " | " + p.text()));
        result.dropped().forEach(d -> System.out.println("LIVE   dropped " + d.bookTitle() + " p=" + d.probability()));
        System.out.println("LIVE stats " + result.stats());
        long in = 0;
        long out = 0;
        int calls = 0;
        for (Map<String, Object> call : jdbc.queryForList("""
                SELECT purpose, prompt_id, mode, vendor, model, status, input_tokens, output_tokens
                FROM llm_call WHERE trace_id = ? ORDER BY started_at""", result.stats().traceId())) {
            System.out.println("LIVE   call " + call);
            calls++;
            in += call.get("input_tokens") == null ? 0 : ((Number) call.get("input_tokens")).longValue();
            out += call.get("output_tokens") == null ? 0 : ((Number) call.get("output_tokens")).longValue();
        }
        System.out.println("LIVE   calls=" + calls + " tokens in=" + in + " out=" + out);

        assertThat(result.outcome()).isEqualTo(RetrievalResult.Outcome.FOUND);
        assertThat(result.passages().get(0).book().id()).isEqualTo(ddd);
        assertThat(result.passages()).allSatisfy(p -> assertThat(p.book().id()).isNotEqualTo(cook));
        assertThat(result.stats().embeddingCallId()).isNotNull();
        assertThat(calls).isGreaterThanOrEqualTo(2);
    }
}
