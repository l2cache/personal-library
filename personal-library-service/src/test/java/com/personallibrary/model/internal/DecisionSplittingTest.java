package com.personallibrary.model.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import com.personallibrary.model.ModelException;

class DecisionSplittingTest {

    private static final String FILE = DecisionFiles.file("questions:\n  q: { type: yes-no, for-each: items }\n",
            "## State\n{{state}}\n\n## Question q\nDoes {{item.text}} apply?\n")
            .replace("variables: []", "variables: [state, items]");

    private static List<DecisionRenderer.RenderedQuestion> questions(int count, String text) {
        List<Map<String, Object>> items = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            items.add(Map.of("key", "k" + i, "text", text));
        }
        return DecisionRenderer.render(DecisionFiles.spec(FILE), Map.of("state", "s", "items", items)).questions();
    }

    @Test
    void everythingFitsInOneRequest() {
        var requests = DecisionSplitter.split("state", questions(10, "x"), new DecisionVendor.Limits(400, 64_000,
                32_000));

        assertThat(requests).hasSize(1);
        assertThat(requests.get(0)).hasSize(10);
    }

    @Test
    void splitsAtTheQuestionCountOfTheVendor() {
        var requests = DecisionSplitter.split("state", questions(850, "x"), new DecisionVendor.Limits(400, 10_000_000,
                10_000_000));

        assertThat(requests).extracting(List::size).containsExactly(400, 400, 50);
    }

    @Test
    void splitsAtTheTokenBudgetOfTheRequestAndRepeatsTheState() {
        // Each question costs about 100 estimated tokens, the state 300: three questions fit into 600.
        String text = "x".repeat(240);
        var all = questions(7, text);
        int perQuestion = DecisionSplitter.tokens(all.get(0));
        String state = "s".repeat(900);
        int budget = DecisionSplitter.estimateTokens(state) + perQuestion * 3 + 1;

        var requests = DecisionSplitter.split(state, all, new DecisionVendor.Limits(400, budget, 32_000));

        assertThat(requests).extracting(List::size).containsExactly(3, 3, 1);
        // Order is kept.
        assertThat(requests.stream().flatMap(List::stream).map(DecisionRenderer.RenderedQuestion::key).toList())
                .isEqualTo(all.stream().map(DecisionRenderer.RenderedQuestion::key).toList());
    }

    @Test
    void aQuestionAboveThePerQuestionLimitIsTooLarge() {
        var all = questions(1, "x".repeat(3_000));

        assertThatThrownBy(() -> DecisionSplitter.split("state", all, new DecisionVendor.Limits(400, 64_000, 500)))
                .isInstanceOf(ModelException.class).extracting("code").isEqualTo("DECISION_TOO_LARGE");
    }

    @Test
    void aStateThatLeavesNoRoomForAQuestionIsTooLarge() {
        var all = questions(1, "x");

        assertThatThrownBy(() -> DecisionSplitter.split("s".repeat(60_000), all,
                new DecisionVendor.Limits(400, 10_000, 5_000))).isInstanceOf(ModelException.class)
                .extracting("code").isEqualTo("DECISION_TOO_LARGE");
    }

    @Test
    void halvingCutsARejectedRequestInTwoAndKeepsOrder() {
        var halves = DecisionSplitter.halve(questions(5, "x"));

        assertThat(halves).extracting(List::size).containsExactly(2, 3);
        assertThat(halves.get(0).get(0).key()).isEqualTo("q#k0");
        assertThat(halves.get(1).get(0).key()).isEqualTo("q#k2");
    }

    @Test
    void aSingleRejectedQuestionCannotBeHalved() {
        assertThatThrownBy(() -> DecisionSplitter.halve(questions(1, "x"))).isInstanceOf(ModelException.class)
                .extracting("code").isEqualTo("DECISION_TOO_LARGE");
    }
}
