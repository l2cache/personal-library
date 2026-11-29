package com.personallibrary.conversation.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.function.Function;

import org.junit.jupiter.api.Test;

/** Which passages of a statement the stance decision gets first. */
class CompareServiceTest {

    @Test
    void theBestSupportingPassagesComeFirstWhateverTheirLabels() {
        List<String> cited = List.of(
                "Unrelated remarks about gardens and weather.",
                "The aggregate root guards the consistency boundary.",
                "Weather again, nothing about structure.",
                "Gardens in spring need water.",
                "The aggregate root guards invariants inside the boundary of consistency.");

        List<String> ordered = CompareService.bestFirst(cited, Function.identity(),
                "The aggregate root guards invariants inside its consistency boundary.");

        // the decision reads only the first three: the two that share the statement's words are among them, best first
        assertThat(ordered.subList(0, 3)).startsWith(cited.get(4), cited.get(1));
        assertThat(ordered).containsExactlyInAnyOrderElementsOf(cited);
    }

    @Test
    void passagesThatShareEquallyManyWordsKeepTheOrderTheItemCitesThem() {
        List<String> cited = List.of("alpha beta", "gamma delta", "epsilon zeta");

        assertThat(CompareService.bestFirst(cited, Function.identity(), "nothing shared here")).isEqualTo(cited);
    }

    @Test
    void wordsAreFoldedAndShortOnesIgnored() {
        assertThat(CompareService.words("Über die Grenze, ÜBER-Grenze; und so")).containsExactly("uber", "grenze");
    }
}
