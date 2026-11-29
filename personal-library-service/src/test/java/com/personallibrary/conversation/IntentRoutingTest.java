package com.personallibrary.conversation;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Arrays;
import java.util.HashSet;

import com.personallibrary.conversation.internal.IntentRouter;
import com.personallibrary.retrieval.ScopeKind;

import org.junit.jupiter.api.Test;

/** Which intents a question can be routed to, and what each intent is for. */
class IntentRoutingTest {

    @Test
    void aSummaryIsAnOptionOnlyForOneBookOrOneSection() {
        for (ScopeKind kind : ScopeKind.values()) {
            boolean oneBookOrSection = kind == ScopeKind.BOOK || kind == ScopeKind.SECTION;
            assertThat(IntentRouter.options(kind).contains(Intent.SUMMARIZE)).as(kind.name())
                    .isEqualTo(oneBookOrSection);
            assertThat(IntentRouter.options(kind)).contains(Intent.ANSWER, Intent.EXPLAIN, Intent.APPLY,
                    Intent.TRANSLATE_EXPLAIN, Intent.RESEARCH);
        }
    }

    @Test
    void aComparisonIsAnOptionForScopesOfSeveralBooksOnly() {
        for (ScopeKind kind : ScopeKind.values()) {
            boolean oneBookOrSection = kind == ScopeKind.BOOK || kind == ScopeKind.SECTION;
            assertThat(IntentRouter.options(kind).contains(Intent.COMPARE)).as(kind.name()).isEqualTo(!oneBookOrSection);
        }
    }

    @Test
    void everyIntentNamesItsPromptAndSaysWhatItIsFor() {
        assertThat(Arrays.stream(Intent.values()).map(Intent::promptId).collect(java.util.stream.Collectors.toSet()))
                .hasSize(Intent.values().length);
        for (Intent intent : Intent.values()) {
            assertThat(intent.promptId()).startsWith("answer/");
            assertThat(intent.routingHint()).isNotBlank();
        }
        assertThat(new HashSet<>(Arrays.asList(Intent.values()))).contains(Intent.ANSWER);
    }

    @Test
    void onlyIntentsThatFindTheirPassagesByQuestionSearch() {
        assertThat(Intent.ANSWER.searches()).isTrue();
        assertThat(Intent.APPLY.searches()).isTrue();
        assertThat(Intent.SUMMARIZE.searches()).isFalse();
        assertThat(Intent.RESEARCH.searches()).isFalse();
        assertThat(Intent.COMPARE.searches()).isFalse();
    }
}
