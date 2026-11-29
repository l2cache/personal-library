package com.personallibrary.conversation.internal;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class NonClaimsTest {

    @ParameterizedTest
    @ValueSource(strings = {
            "I'm reading \"the second one\" as the Value Object pattern from the previous answer.",
            "I\u2019m reading your question as one about the aggregate root.",
            "I read your question as asking about persistence.",
            "Taking \"it\" to mean the repository, the answer is below.",
            "Assuming you mean the second edition.",
            "Reading the question as a comparison between the two books.",
            "By \"root\" I understand the aggregate root.",
            "The passages don't say whether roots can be nested.",
            "The passages do not say how large an aggregate should be.",
            "The selected books do not discuss event sourcing.",
            "The sources only mention the idea in passing.",
            "None of the selected books discusses sharding.",
            "There is no mention of snapshots in the passages.",
            "There's nothing in the sources about transactions across aggregates.",
            "Nothing in the passages settles this.",
            "I couldn't find a definition of a bounded context in the passages.",
            "Unfortunately the passages do not cover testing.",
            "## Aggregates",
            "### What the books say",
            "**Aggregate roots**",
            "Aggregate Roots and Invariants",
            "Here is what the books say:",
            "Which of the two do you mean?",
            "- **Entities**",
    })
    void remarksAboutTheQuestionAndTheEvidenceAndStructureAreNotClaims(String sentence) {
        assertThat(NonClaims.isNonClaim(sentence)).as(sentence).isTrue();
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "The aggregate root guards the consistency boundary.",
            "Aggregates are loaded and stored as a whole.",
            "The passages don't say whether roots can be nested, but nested roots break the invariant.",
            "The books do not cover testing; however, tests belong to the domain layer.",
            "I'm reading the second one as the Entity pattern, which is defined by identity.",
            "The passages mention that repositories hide persistence.",
            "The selected books argue that roots guard invariants.",
            "Repositories do not expose their storage.",
            "There is no way to reach an inner entity except through the root.",
            "I think roots are the best design.",
            "An entity is defined by identity, not by its attributes.",
            "Nothing prevents a root from referencing another root by identity.",
    })
    void aGenuineClaimIsLeftToTheModel(String sentence) {
        assertThat(NonClaims.isNonClaim(sentence)).as(sentence).isFalse();
    }
}
