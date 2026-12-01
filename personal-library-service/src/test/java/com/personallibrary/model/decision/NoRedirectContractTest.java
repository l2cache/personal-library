package com.personallibrary.model.decision;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import com.personallibrary.model.CallContext;
import com.personallibrary.model.ClassificationGateway;
import com.personallibrary.model.DecisionCall;
import com.personallibrary.model.EmbeddingGateway;
import com.personallibrary.model.GenerationGateway;
import com.personallibrary.model.ModelException;
import com.personallibrary.model.ModelOverride;
import com.personallibrary.model.PromptCall;
import com.personallibrary.model.decision.MockVendorServer.Reply;

/**
 * The rule "no client follows a redirect; a key goes only to its vendor's origin": every vendor mock answers 307 to a
 * second server, and each online call (Anthropic, OpenAI, the TypeSafe decision model, also streaming) must fail with
 * {@code VENDOR_REDIRECT_REFUSED} naming the vendor, the status and the target host, while the second server receives
 * no request at all. Voyage is covered in {@code VoyageEmbeddingVendorTest}.
 */
class NoRedirectContractTest extends AbstractDecisionContractTest {

    private static final MockVendorServer OTHER = new MockVendorServer();

    @Autowired
    GenerationGateway generation;
    @Autowired
    EmbeddingGateway embeddings;
    @Autowired
    ClassificationGateway classification;

    @AfterAll
    static void stopOther() {
        OTHER.close();
    }

    @BeforeEach
    void redirect() {
        for (MockVendorServer vendor : List.of(ANTHROPIC, OPENAI, TYPESAFE)) {
            vendor.requests().clear();
            vendor.respondWith(r -> Reply.status(307, "", Map.of("Location", OTHER.baseUrl() + "/secret/path?q=1")));
        }
        OTHER.requests().clear();
        OTHER.respondWith(r -> Reply.json("{}"));
    }

    private void refused(Runnable call, String vendor) {
        assertThatThrownBy(call::run).isInstanceOf(ModelException.class).satisfies(e -> {
            ModelException m = (ModelException) e;
            assertThat(m.code()).isEqualTo("VENDOR_REDIRECT_REFUSED");
            assertThat(m.getMessage()).containsIgnoringCase(vendor).contains("HTTP 307")
                    .contains("redirecting to http://127.0.0.1").contains("not followed")
                    .doesNotContain("/secret").doesNotContain("test-");
        });
        assertThat(OTHER.requests()).as("the redirect target was asked").isEmpty();
    }

    private static PromptCall anthropic(String purpose) {
        return PromptCall.of("system/ping", Map.of("word", "pong"), CallContext.of(purpose));
    }

    private static PromptCall openai(String purpose) {
        return anthropic(purpose).withOverrides(ModelOverride.model("openai", "gpt-5.5"));
    }

    @Test
    void anthropicGenerationRefusesARedirect() {
        refused(() -> generation.complete(anthropic("noredirect.anthropic")), "anthropic");
        assertThat(ANTHROPIC.requests()).hasSize(1); // not retried: a redirect is no transient failure
    }

    @Test
    void anthropicStreamingRefusesARedirect() {
        refused(() -> generation.stream(anthropic("noredirect.anthropic.stream"), t -> {
        }), "anthropic");
    }

    @Test
    void openAiGenerationRefusesARedirectAlsoWhenStreaming() {
        refused(() -> generation.complete(openai("noredirect.openai")), "openai");
        refused(() -> generation.stream(openai("noredirect.openai.stream"), t -> {
        }), "openai");
    }

    @Test
    void openAiEmbeddingsRefuseARedirect() {
        refused(() -> embeddings.embed(EmbeddingGateway.Call.of(List.of("alpha"), EmbeddingGateway.Purpose.QUERY,
                CallContext.of("noredirect.embed"))), "openai");
    }

    @Test
    void openAiDecisionsRefuseARedirect() {
        refused(() -> classification.decide(DecisionCall.of("system/ping-decision",
                Map.of("message", DecisionWire.MESSAGE), CallContext.of("noredirect.decision.openai"))
                .withOverrides(ModelOverride.model("openai", "gpt-6-luna"))), "openai");
    }

    @Test
    void typeSafeDecisionsRefuseARedirect() {
        assertThatThrownBy(() -> classification.decide(DecisionCall.of("system/ping-decision",
                Map.of("message", DecisionWire.MESSAGE), CallContext.of("noredirect.decision.typesafe"))))
                .isInstanceOf(ModelException.class);
        assertThat(OTHER.requests()).isEmpty(); // the JDK client never follows (Redirect.NEVER is its default)
    }
}
