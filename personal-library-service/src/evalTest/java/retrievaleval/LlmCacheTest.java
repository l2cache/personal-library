package retrievaleval;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.personallibrary.model.GenerationResult;
import com.personallibrary.model.ResolvedModel;
import com.personallibrary.model.TokenUsage;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The cache, the ledger, the spend cap and the vendor-family guard around a generation call. */
class LlmCacheTest {

    @TempDir
    Path out;

    private static Map<String, Object> questionVars(String text) {
        Map<String, Object> vars = new LinkedHashMap<>();
        vars.put("passages", List.of(Map.of("label", "P1", "text", text)));
        return vars;
    }

    private TestSupport.FakeGateway gateway() {
        return new TestSupport.FakeGateway(call -> "{\"question\":\"q\"}");
    }

    @Test
    void aSecondCallWithTheSameInputsIsServedFromTheCacheAndCountedAsSuch() {
        TestSupport.FakeGateway gateway = gateway();
        Ledger ledger = new Ledger();
        Llm llm = TestSupport.llm(out, gateway, new EvalConfig(), new Budget(0), ledger);

        Llm.Result first = llm.call("questions", "eval/question", questionVars("alpha"), "openai", "gpt-5.5", 400);
        Llm.Result second = llm.call("questions", "eval/question", questionVars("alpha"), "openai", "gpt-5.5", 400);

        assertThat(first.cached()).isFalse();
        assertThat(second.cached()).isTrue();
        assertThat(gateway.total()).isEqualTo(1);
        assertThat(ledger.phase("questions").calls.get()).isEqualTo(1);
        assertThat(ledger.phase("questions").cached.get()).isEqualTo(1);
        assertThat(second.usd()).isEqualTo(first.usd()).isGreaterThan(0);
    }

    @Test
    void aNewRunOnTheSameDirectoryMakesNoVendorCall() {
        TestSupport.FakeGateway first = gateway();
        Llm llm = TestSupport.llm(out, first, new EvalConfig(), new Budget(0), new Ledger());
        for (String t : List.of("a", "b", "c")) {
            llm.call("questions", "eval/question", questionVars(t), "openai", "gpt-5.5", 400);
        }

        TestSupport.FakeGateway second = gateway();
        Ledger ledger = new Ledger();
        Llm again = TestSupport.llm(out, second, new EvalConfig(), new Budget(0), ledger);
        for (String t : List.of("a", "b", "c")) {
            assertThat(again.call("questions", "eval/question", questionVars(t), "openai", "gpt-5.5", 400).cached()).isTrue();
        }

        assertThat(second.total()).isZero();
        assertThat(ledger.vendorCalls()).isZero();
        assertThat(ledger.paidNow()).isZero();
    }

    @Test
    void aChangedPromptInvalidatesOnlyItsOwnPhase() throws Exception {
        TestSupport.FakeGateway gateway = gateway();
        Llm llm = TestSupport.llm(out, gateway, new EvalConfig(), new Budget(0), new Ledger());
        Map<String, Object> judgeVars = Map.of("question", "q", "passages", List.of(Map.of("label", "J1", "path", "p", "text", "t")));
        llm.call("questions", "eval/question", questionVars("a"), "openai", "gpt-5.5", 400);
        llm.call("judge", "eval/judge", judgeVars, "anthropic", "claude-sonnet-5-5", 400);

        Path judgePrompt = out.resolve("prompts/eval/judge.md");
        Files.writeString(judgePrompt, Files.readString(judgePrompt) + "\nBe strict.\n");
        TestSupport.FakeGateway after = gateway();
        Llm edited = TestSupport.llm(out, after, new EvalConfig(), new Budget(0), new Ledger());

        assertThat(edited.call("questions", "eval/question", questionVars("a"), "openai", "gpt-5.5", 400).cached()).isTrue();
        assertThat(edited.call("judge", "eval/judge", judgeVars, "anthropic", "claude-sonnet-5-5", 400).cached()).isFalse();
        assertThat(after.count("eval/question")).isZero();
        assertThat(after.count("eval/judge")).isEqualTo(1);
    }

    @Test
    void anotherModelOrAnotherInputIsAnotherResult() {
        TestSupport.FakeGateway gateway = gateway();
        Llm llm = TestSupport.llm(out, gateway, new EvalConfig(), new Budget(0), new Ledger());
        llm.call("questions", "eval/question", questionVars("a"), "openai", "gpt-5.5", 400);
        llm.call("questions", "eval/question", questionVars("a"), "anthropic", "claude-sonnet-5-5", 400);
        llm.call("questions", "eval/question", questionVars("b"), "openai", "gpt-5.5", 400);
        assertThat(gateway.total()).isEqualTo(3);
    }

    @Test
    void theOrderOfTheVariablesDoesNotChangeTheKey() {
        TestSupport.FakeGateway gateway = gateway();
        Llm llm = TestSupport.llm(out, gateway, new EvalConfig(), new Budget(0), new Ledger());
        Map<String, Object> ab = new LinkedHashMap<>();
        ab.put("a", "1");
        ab.put("passages", List.of());
        Map<String, Object> ba = new LinkedHashMap<>();
        ba.put("passages", List.of());
        ba.put("a", "1");
        llm.call("questions", "eval/question", ab, "openai", "gpt-5.5", 400);
        llm.call("questions", "eval/question", ba, "openai", "gpt-5.5", 400);
        assertThat(gateway.total()).isEqualTo(1);
    }

    @Test
    void theSpendCapStopsBeforeTheCallThatCouldExceedIt() {
        TestSupport.FakeGateway gateway = new TestSupport.FakeGateway(call -> "{\"x\":1}", 1000, 100);
        Budget budget = new Budget(0.006);
        Llm llm = TestSupport.llm(out, gateway, new EvalConfig(), budget, new Ledger());
        Map<String, Object> vars = Map.of("question", "q", "passages", List.of(Map.of("label", "J1", "path", "p", "text", "t")));

        // each call costs 1000 x $2 + 100 x $10 per million = $0.003 and is reserved at its worst case first
        llm.call("judge", "eval/judge", vars, "anthropic", "claude-sonnet-5-5", 300);
        assertThatThrownBy(() -> llm.call("judge", "eval/judge", Map.of("question", "q2", "passages", List.of()), "anthropic",
                "claude-sonnet-5-5", 300)).isInstanceOf(SpendCapReached.class).hasMessageContaining("cap");

        assertThat(gateway.total()).isEqualTo(1);
        assertThat(budget.spent()).isLessThanOrEqualTo(0.006).isGreaterThan(0);
        assertThat(budget.stopped()).isTrue();
        // a result that is already paid for is still served
        assertThat(llm.call("judge", "eval/judge", vars, "anthropic", "claude-sonnet-5-5", 300).cached()).isTrue();
    }

    @Test
    void aFailedCallReleasesItsReservation() {
        TestSupport.FakeGateway failing = new TestSupport.FakeGateway(call -> {
            throw new IllegalStateException("vendor down");
        });
        Budget budget = new Budget(0.01);
        Llm llm = TestSupport.llm(out, failing, new EvalConfig(), budget, new Ledger());
        for (int i = 0; i < 5; i++) {
            assertThatThrownBy(() -> llm.call("judge", "eval/judge", Map.of("question", "q", "passages", List.of()), "anthropic",
                    "claude-sonnet-5-5", 300)).isInstanceOf(IllegalStateException.class).hasMessageContaining("vendor down");
        }
        assertThat(budget.stopped()).isFalse();
        assertThat(budget.spent()).isZero();
    }

    @Test
    void aCallAnsweredByAnotherVendorFamilyIsRefusedUnlessTheRunIsOffline() {
        com.personallibrary.model.GenerationGateway substituting = new TestSupport.FakeGateway(call -> "{}") {
            @Override
            public GenerationResult complete(com.personallibrary.model.PromptCall call) {
                return new GenerationResult(UUID.randomUUID(), "{}", "{}", TokenUsage.of(10, 1),
                        new ResolvedModel("anthropic", "claude-haiku-5-5", "openai", "gpt-5.5", "prompt", "no key"), "gpt-5.5", 1,
                        UUID.randomUUID(), 1, "stop");
            }
        };
        PromptFiles prompts = new PromptFiles(out.resolve("prompts"));
        prompts.install();
        Llm online = new Llm(substituting, prompts, new FileCache(out.resolve("cache")), new Ledger(), new Budget(0), new EvalConfig(), false);

        assertThatThrownBy(() -> online.call("v2.context", "eval/context", Map.of("a", "1"), "anthropic", "claude-haiku-5-5", 300))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("model families");
        Llm offline = new Llm(substituting, prompts, new FileCache(out.resolve("cache2")), new Ledger(), new Budget(0), new EvalConfig(), true);
        assertThat(offline.call("v2.context", "eval/context", Map.of("a", "1"), "anthropic", "claude-haiku-5-5", 300).text()).isEqualTo("{}");
    }
}
