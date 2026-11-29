package com.personallibrary.conversation.internal;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** The pre-filter is narrow: what it skips is certain, everything else is checked by the model. */
class NonClaimsTest {

    @ParameterizedTest
    @ValueSource(strings = {
            // the real runs
            "I'm reading \"the second one\" as the external DSL, the second item in the internal-versus-external pair.",
            "The passages don't say whether Kotlin helps with building external DSLs.",
            "**What the passages say about DSLs**",
            // how the question was read, naming the question or quoting its words
            "I\u2019m reading \u201cthe second one\u201d as the Value Object pattern from the previous answer.",
            "I read your question as asking about persistence.",
            "I take the question to mean the aggregate root.",
            // the limits of the evidence, nothing asserted after them
            "The passages do not say how large an aggregate should be.",
            "The passages don\u2019t say whether roots can be nested.",
            "The selected books do not discuss event sourcing.",
            "None of the selected books discusses sharding.",
            "There is no mention of snapshots in the passages.",
            "Nothing in the passages settles this.",
            // structure
            "## Aggregates",
            "### What the books say",
            "Here is what the books say:",
            "Which of the two do you mean?",
    })
    void whatIsCertainlyNotAClaimIsSkipped(String sentence) {
        assertThat(NonClaims.isNonClaim(sentence)).as(sentence).isTrue();
    }

    @ParameterizedTest
    @ValueSource(strings = {
            // ordinary statements about the subject, also negations and conditions
            "The library does not support transactions.",
            "The documents do not need a schema.",
            "The results do not depend on the order of insertion.",
            "The books never use mocks.",
            "The text does not contain NUL bytes.",
            "If you use the ORM, lazy loading breaks invariants.",
            "If you mean the second edition, the chapter was removed.",
            "Reading the database on every request is slow.",
            "Reading the file twice doubles the cost.",
            "Understanding the invariants is essential to designing roots.",
            "Treating the aggregate as a unit guarantees consistency.",
            "Assuming the root is loaded, its children are available without queries.",
            "I assume the aggregate is small.",
            "We consider eventual consistency harmful for aggregates.",
            "The aggregate root guards the consistency boundary.",
            "Aggregates are loaded and stored as a whole.",
            "Repositories do not expose their storage.",
            "There is no way to reach an inner entity except through the root.",
            "Nothing prevents a root from referencing another root by identity.",
            "I think roots are the best design.",
            "The sources only mention the idea in passing.",
            // evidence-limit openings that assert something after them
            "The passages don't say whether roots can be nested and nested roots break the invariant.",
            "The passages don't say why (Kotlin was created in 2011).",
            "The passages don't say why \u2014 Kotlin was created in 2011.",
            "The passages don't say why - Kotlin was created in 2011.",
            "The passages do not cover testing; however, tests belong to the domain layer.",
            "The passages don't say whether roots can be nested, but nested roots break the invariant.",
            "The passages do not say much, which means Kotlin is new.",
            // lead-ins and headings that assert
            "Note: Kotlin was created in 2011:",
            "Kotlin was created in 2011, as the following shows:",
            "Isn't it true that Kotlin was created in 2011?",
            "Kotlin Was Created By JetBrains",
            "**Kotlin was created in 2011**",
            "## Kotlin was created in 2011",
            "I'm reading the second one as the Entity pattern, which is defined by identity.",
    })
    void whenUnsureTheSentenceGoesToTheModel(String sentence) {
        assertThat(NonClaims.isNonClaim(sentence)).as(sentence).isFalse();
    }
}
