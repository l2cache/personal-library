package retrievaleval;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The one token estimate: conservative, and the same number in the dry run, the reservation and the report. */
class TokensTest {

    @Test
    void latinTextIsThreeCharactersToATokenAndNonLatinTextTwo() {
        assertThat(Tokens.estimate("a".repeat(300))).isEqualTo(100);
        String russian = "Это текст на русском языке, он длиннее.";
        String japanese = "日本語のテキストです";
        assertThat(Tokens.estimate(russian)).isEqualTo((russian.length() + 1) / 2);
        assertThat(Tokens.estimate(japanese)).isEqualTo((japanese.length() + 1) / 2);
        assertThat(Tokens.estimate("")).isZero();
        assertThat(Tokens.estimate((String) null)).isZero();
    }

    @Test
    void aTextIsNonLatinOnlyWhenMostOfItsLettersAre() {
        assertThat(Tokens.nonLatin("Plain English with one слово in it")).isFalse();
        assertThat(Tokens.nonLatin("Это почти всё по-русски with two words")).isTrue();
        assertThat(Tokens.nonLatin("12345 !!! ???")).as("no letters at all").isFalse();
        assertThat(Tokens.nonLatin("naïve café résumé")).as("accents are still Latin").isFalse();
    }

    @Test
    void theEstimateIsHigherThanTheOldQuarterOfTheCharacters() {
        String text = "The aggregate root guards the consistency boundary of the aggregate. ".repeat(20);
        assertThat(Tokens.estimate(text)).isGreaterThan(text.length() / 4L).isEqualTo((text.length() + 2) / 3);
    }

    @Test
    void theSpendCapReservationUsesTheSameEstimate(@TempDir Path out) {
        // a prompt whose estimated input alone is more than the whole cap is refused before any call
        TestSupport.FakeGateway gateway = new TestSupport.FakeGateway(call -> "{}");
        EvalConfig config = TestSupport.smallConfig();
        Llm llm = TestSupport.llm(out, gateway, config, new Budget(0.00001), new Ledger());
        String text = "x".repeat(60_000);
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> llm.call("questions", "eval/question", questionVars(text), "openai", "gpt-5.5", 80))
                .isInstanceOf(SpendCapReached.class);
        assertThat(gateway.total()).isZero();
        // the reservation is the estimate of the prompt file plus the variables, at the price of the model
        PromptFiles prompts = new PromptFiles(out.resolve("prompts"));
        long estimated = Tokens.estimate(prompts.text("eval/question")) + Tokens.estimate(Json.canonical(withBoundary(questionVars(text)))) + 50;
        assertThat(llm.usd("gpt-5.5", estimated, 80)).isGreaterThan(0.00001);
    }

    private static Map<String, Object> withBoundary(Map<String, Object> vars) {
        Map<String, Object> copy = new java.util.HashMap<>(vars);
        copy.put("boundary", "b" + Json.hashOf(vars).substring(0, 12));
        return copy;
    }

    private static Map<String, Object> questionVars(String text) {
        Map<String, Object> vars = new java.util.LinkedHashMap<>();
        vars.put("factual", true);
        vars.put("conceptual", false);
        vars.put("howto", false);
        vars.put("paraphrase", false);
        vars.put("keyword", false);
        vars.put("multi", false);
        vars.put("cross", false);
        vars.put("unanswerable", false);
        vars.put("passages", List.of(Map.of("label", "P1", "book", "B", "path", "p", "text", text)));
        vars.put("bannedInstruction", "");
        vars.put("variation", "0.0");
        return vars;
    }
}
