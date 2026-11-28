package com.personallibrary.model.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.personallibrary.model.CallContext;
import com.personallibrary.model.ModelCatalog;
import com.personallibrary.model.ModelResolver;
import com.personallibrary.model.ModelRole;
import com.personallibrary.model.PromptCall;
import com.personallibrary.model.PromptDocument;
import com.personallibrary.model.PromptRepository;
import com.personallibrary.model.ResolvedModel;
import com.personallibrary.model.TokenUsage;

import tools.jackson.databind.json.JsonMapper;

/** What the gateway records when a stream is cut short or the call log itself fails (no database needed). */
class GatewayFailureModesTest {

    private final List<LlmCallEntry> written = new ArrayList<>();
    private LlmCallLog callLog;
    private GenerationVendor vendor;
    private DefaultGenerationGateway gateway;

    @BeforeEach
    void setUp() {
        PromptRepository prompts = mock(PromptRepository.class);
        PromptDocument doc = new PromptDocument("t/p", 1, ModelRole.GENERATION, "stub", "stub", List.of(),
                Map.of(), "## User\nhi\n", "sha", java.util.UUID.randomUUID(), "file");
        when(prompts.get("t/p")).thenReturn(doc);
        ModelResolver resolver = mock(ModelResolver.class);
        when(resolver.resolve(any(), anyString(), anyString(), any()))
                .thenReturn(new ResolvedModel("stub", "stub", "stub", "stub", "prompt", null));
        ModelCatalog catalog = mock(ModelCatalog.class);
        when(catalog.capabilities(anyString(), anyString())).thenReturn(com.personallibrary.model.ModelCapabilities
                .unknown("stub", "stub"));
        VendorRegistry vendors = mock(VendorRegistry.class);
        vendor = mock(GenerationVendor.class);
        when(vendors.generation("stub")).thenReturn(vendor);
        callLog = mock(LlmCallLog.class);
        when(callLog.writeQuietly(any())).thenAnswer(inv -> {
            LlmCallEntry e = inv.getArgument(0);
            written.add(e);
            return e.id;
        });
        gateway = new DefaultGenerationGateway(prompts, resolver, catalog, vendors, callLog, JsonMapper.builder().build());
    }

    private PromptCall call() {
        return PromptCall.of("t/p", Map.of(), CallContext.of("test.stream"));
    }

    @Test
    void aVendorErrorMidStreamKeepsThePartialAnswerAndTheTokensKnownSoFar() {
        when(vendor.stream(any(), any())).thenAnswer(inv -> {
            Consumer<String> sink = inv.getArgument(1);
            sink.accept("partial ");
            sink.accept("answer");
            throw new StreamInterruptedException(new IllegalStateException("connection reset"),
                    TokenUsage.of(11, 3), "stub-1", Map.of("id", "msg_1", "interrupted", "reset"));
        });
        List<String> received = new ArrayList<>();

        assertThatThrownBy(() -> gateway.stream(call(), received::add)).hasMessageContaining("connection reset");

        assertThat(received).containsExactly("partial ", "answer");
        assertThat(written).singleElement().satisfies(e -> {
            assertThat(e.status).isEqualTo("ERROR");
            assertThat(e.responseText).isEqualTo("partial answer");
            assertThat(e.usage).isEqualTo(TokenUsage.of(11, 3));
            assertThat(e.answeringModel).isEqualTo("stub-1");
            assertThat(e.response.toString()).contains("msg_1");
            assertThat(e.error).startsWith("MODEL_CALL_FAILED");
        });
    }

    @Test
    void aConsumerThatGoesAwayIsACancellationAndItsOwnErrorIsRethrown() {
        IllegalStateException abort = new IllegalStateException("client disconnected");
        when(vendor.stream(any(), any())).thenAnswer(inv -> {
            Consumer<String> sink = inv.getArgument(1);
            sink.accept("one ");
            sink.accept("two");
            return null; // not reached
        });
        int[] seen = { 0 };

        assertThatThrownBy(() -> gateway.stream(call(), delta -> {
            if (++seen[0] == 2) {
                throw abort;
            }
        })).isSameAs(abort);

        assertThat(written).singleElement().satisfies(e -> {
            assertThat(e.status).isEqualTo("CANCELLED");
            assertThat(e.responseText).isEqualTo("one ");
            assertThat(e.error).contains("client disconnected");
        });
    }

    @Test
    void aFailingCallLogNeverReplacesTheResultOfTheCall() {
        org.mockito.Mockito.doReturn(null).when(callLog).writeQuietly(any());
        when(vendor.call(any())).thenReturn(new GenerationVendor.Response("the answer", TokenUsage.of(5, 2), "stub",
                "stop", new java.util.LinkedHashMap<>(Map.of("id", "x"))));

        var result = gateway.complete(call());

        assertThat(result.text()).isEqualTo("the answer");
        assertThat(result.callId()).isNull();
    }

    @Test
    void aFailingCallLogNeverReplacesTheErrorOfTheCall() {
        org.mockito.Mockito.doReturn(null).when(callLog).writeQuietly(any());
        when(vendor.call(any())).thenThrow(new IllegalStateException("vendor down"));

        assertThatThrownBy(() -> gateway.complete(call())).hasMessageContaining("vendor down")
                .extracting("code").isEqualTo("MODEL_CALL_FAILED");
    }
}
