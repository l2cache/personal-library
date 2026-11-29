package com.personallibrary.retrieval;

import static com.personallibrary.retrieval.RetrievalLibrary.sec;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.reset;

import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.personallibrary.AbstractIntegrationTest;
import com.personallibrary.LibraryFixture;
import com.personallibrary.catalog.IndexingProgress;
import com.personallibrary.model.ClassificationGateway;
import com.personallibrary.model.DecisionAnswer;
import com.personallibrary.model.DecisionOutcome;
import com.personallibrary.model.EmbeddingGateway;
import com.personallibrary.model.ModelException;
import com.personallibrary.model.ModelOverride;
import com.personallibrary.model.ModelResolver;
import com.personallibrary.model.ModelRole;
import com.personallibrary.model.ResolvedModel;
import com.personallibrary.processing.EmbeddingSpaces;
import com.personallibrary.processing.SectionTree.Kind;
import com.personallibrary.retrieval.RetrievalResult.Note;
import com.personallibrary.retrieval.RetrievalResult.Outcome;
import tools.jackson.databind.ObjectMapper;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;

/**
 * The relevance filter says what it knows: a passage is relevant, judged not relevant (with its probability) or could
 * not be judged (with the reason); a passage that could not be judged is never reported as irrelevant, and a decision
 * that cannot run at all degrades to the unfiltered result with an explicit flag instead of failing the search.
 */
@AutoConfigureMockMvc
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class RelevanceHonestyIT extends AbstractIntegrationTest {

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
    @MockitoSpyBean
    ClassificationGateway classification;
    @MockitoSpyBean
    ModelResolver resolver;

    final String u = String.valueOf(System.nanoTime());
    UUID book;

    @BeforeAll
    void seed() throws Exception {
        LibraryFixture lib = new LibraryFixture(mvc, json);
        book = lib.upload("Relevance Honesty " + u, List.of("Rita Relevant"), List.of());
        new RetrievalLibrary(jdbc, embeddings, spaces, progress).seed(book, 1, false, true, List.of(
                sec("Quorum", Kind.CHAPTER, -1,
                        "The quorum protocol requires a majority of replicas to agree on every write.",
                        "A quorum read contacts a majority of replicas and returns the newest version.",
                        "Replica placement across zones decides the quorum failure behaviour.",
                        "Quorum sizes trade latency against durability in a replicated store.")));
    }

    @AfterEach
    void clean() {
        reset(classification, resolver);
    }

    private RetrievalResult search(String query, String settings) {
        return retriever.retrieve(new PassageRetriever.Request(query, new SourceScope.OneBook(book),
                RetrievalSettings.fromJson(settings)));
    }

    private static final String ON = "{\"limit\":4,\"neighbours\":0,\"relevance\":{\"enabled\":true,\"maxCandidates\":4,\"threshold\":0.2}}";

    @Test
    void aRefusedOrInvalidAnswerLeavesThePassageKeptAndFlaggedNeverDropped() throws Exception {
        String query = "quorum majority replicas " + u;
        doAnswer(call -> {
            DecisionOutcome real = (DecisionOutcome) call.callRealMethod();
            // rebuild the outcome with the answer of the first passage refused and of the second one invalid
            List<String> keys = real.itemKeys("relevant");
            Map<String, DecisionAnswer> answers = new LinkedHashMap<>();
            for (int i = 0; i < keys.size(); i++) {
                DecisionAnswer a = real.answer("relevant", keys.get(i));
                answers.put("relevant#" + keys.get(i), i == 0 ? new DecisionAnswer.Refused("policy")
                        : i == 1 ? new DecisionAnswer.Failed("MODEL_OUTPUT_INVALID", "not a probability") : a);
            }
            return new DecisionOutcome(null, real.callIds(), real.resolved(), real.model(), real.promptVersion(),
                    real.revisionId(), real.usage(), real.latencyMs(), answers, Map.of("relevant", keys));
        }).when(classification).decide(any());

        RetrievalResult r = search(query, ON);

        assertThat(r.relevance().requested()).isTrue();
        assertThat(r.relevance().applied()).isTrue();
        assertThat(r.relevance().unjudged()).isEqualTo(2);
        assertThat(r.notes()).contains(Note.RELEVANCE_PARTLY_UNJUDGED);
        var notJudged = r.passages().stream()
                .filter(p -> p.relevance().status() == FoundPassage.RelevanceVerdict.Status.NOT_JUDGED).toList();
        assertThat(notJudged).hasSize(2).allSatisfy(p -> {
            assertThat(p.relevance().probability()).isNull();
            assertThat(p.relevance().reason()).isNotBlank();
        });
        assertThat(r.dropped()).extracting(d -> d.chunkId()).doesNotContainAnyElementsOf(
                notJudged.stream().map(FoundPassage::chunkId).toList());
    }

    @Test
    void aWholeVendorFailureGivesTheUnfilteredResultWithAFlagAfterThePaidEmbedding() {
        doThrow(new ModelException(HttpStatus.UNAUTHORIZED, "VENDOR_AUTH_FAILED", "key rejected"))
                .when(classification).decide(any());

        RetrievalResult r = search("quorum failure behaviour " + u, ON);

        assertThat(r.outcome()).isEqualTo(Outcome.FOUND);
        assertThat(r.passages()).isNotEmpty();
        assertThat(r.relevance().requested()).isTrue();
        assertThat(r.relevance().applied()).isFalse();
        assertThat(r.relevance().reason()).contains("VENDOR_AUTH_FAILED");
        assertThat(r.notes()).contains(Note.RELEVANCE_UNAVAILABLE);
        assertThat(r.stats().embeddingCallId()).isNotNull();
        // no verdict is invented for a passage nobody judged
        assertThat(r.passages()).allSatisfy(p -> assertThat(p.relevance()).isNull());
        assertThat(r.dropped()).isEmpty();
    }

    @Test
    void aVendorThatCannotBeResolvedDegradesTheSameWay() {
        doThrow(new ModelException(HttpStatus.BAD_REQUEST, "MODEL_NOT_IN_CATALOG", "no such model"))
                .when(resolver).resolve(eq(ModelRole.CLASSIFICATION), any(), any(), any());

        RetrievalResult r = search("quorum sizes " + u, ON);

        assertThat(r.passages()).isNotEmpty();
        assertThat(r.relevance().applied()).isFalse();
        assertThat(r.relevance().reason()).contains("MODEL_NOT_IN_CATALOG");
    }

    @Test
    void theRememberedVerdictBelongsToTheModelThatReallyAnswered() {
        String query = "quorum latency durability " + u;
        RetrievalResult first = search(query, ON);
        RetrievalResult again = search(query, ON);
        assertThat(first.stats().judged()).isPositive();
        assertThat(again.stats().judged()).isZero();
        assertThat(again.stats().memoised()).isEqualTo(first.stats().judged());

        // the same request now resolves to another model (a substitution, a role switch): asked again
        java.util.concurrent.atomic.AtomicBoolean firstOnly = new java.util.concurrent.atomic.AtomicBoolean(true);
        doAnswer(call -> {
            ResolvedModel real = (ResolvedModel) call.callRealMethod();
            if (!firstOnly.getAndSet(false)) {
                return real; // only the filter's own question is affected, the gateway resolves for real
            }
            return new ResolvedModel(real.vendorRequested(), real.modelRequested(), real.vendor(),
                    real.model() + "-other", real.source(), real.substitutionReason());
        }).when(resolver).resolve(eq(ModelRole.CLASSIFICATION), any(), any(), any(ModelOverride.class));
        RetrievalResult other = search(query, ON);
        assertThat(other.stats().judged()).isEqualTo(first.stats().judged());
        assertThat(other.stats().memoised()).isZero();
    }

    @Test
    void theHeadingIsInsideTheUntrustedBoundary() throws Exception {
        String file = new String(getClass().getResourceAsStream("/prompts/answer/passage-relevance.md")
                .readAllBytes(), StandardCharsets.UTF_8);
        String item = file.substring(file.indexOf("## Question relevant"));
        int open = item.indexOf("<{{boundary}}>");
        int close = item.indexOf("</{{boundary}}>");
        assertThat(open).isNotNegative();
        assertThat(item.indexOf("{{item.heading}}")).isGreaterThan(open).isLessThan(close);
        assertThat(item.indexOf("{{item.text}}")).isGreaterThan(open).isLessThan(close);
    }
}
