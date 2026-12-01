package retrievaleval;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The default price table and what a configuration file does to it. */
class PricesTest {

    @Test
    void theDefaultsAreTheCurrentAnthropicListPrices() {
        EvalConfig config = new EvalConfig();
        assertThat(config.price("claude-haiku-5-5").input).isEqualTo(0.10);
        assertThat(config.price("claude-haiku-5-5").output).isEqualTo(0.50);
        assertThat(config.price("claude-sonnet-5-5").input).isEqualTo(2);
        assertThat(config.price("claude-sonnet-5-5").output).isEqualTo(10);
        assertThat(config.price("claude-opus-5-5").input).isEqualTo(4);
        assertThat(config.price("claude-opus-5-5").output).isEqualTo(20);
        assertThat(config.priced("gpt-5.5")).isTrue();
        assertThat(config.priced("voyage-4")).isTrue();
        assertThat(config.priced("rerank-2.5")).isTrue();
    }

    @Test
    void aPricesMapInTheConfigurationFileIsMergedIntoTheDefaults(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("config.json");
        Files.writeString(file, "{\"prices\": {\"claude-sonnet-5-5\": {\"input\": 2.5, \"output\": 12}, \"new-model\": {\"input\": 1, \"output\": 3}}}");

        EvalConfig config = EvalConfig.load(file);

        assertThat(config.price("claude-sonnet-5-5").input).isEqualTo(2.5);
        assertThat(config.price("claude-sonnet-5-5").output).isEqualTo(12);
        assertThat(config.price("new-model").output).isEqualTo(3);
        assertThat(config.priced("claude-haiku-5-5")).as("a model the file does not name keeps its price").isTrue();
        assertThat(config.price("claude-haiku-5-5").input).isEqualTo(0.10);
        assertThat(config.priced("voyage-4")).isTrue();
    }
}
