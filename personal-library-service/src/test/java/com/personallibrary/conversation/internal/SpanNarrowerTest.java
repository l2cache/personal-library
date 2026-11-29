package com.personallibrary.conversation.internal;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class SpanNarrowerTest {

    private static final String TEXT = "Gardens need water in summer. The aggregate root guards the consistency "
            + "boundary of the aggregate. Winter is quiet.";

    @Test
    void picksTheSentenceThatSharesTheMostWordsWithTheClaim() {
        SpanNarrower.Range range = SpanNarrower.narrow("The aggregate root guards a consistency boundary.", TEXT);

        assertThat(TEXT.substring(range.start(), range.end()))
                .isEqualTo("The aggregate root guards the consistency boundary of the aggregate.");
    }

    @Test
    void aPassageThatSharesNoWordWithTheClaimStaysWhole() {
        SpanNarrower.Range range = SpanNarrower.narrow("Quantum entanglement", TEXT);

        assertThat(range).isEqualTo(new SpanNarrower.Range(0, TEXT.length()));
    }

    @Test
    void aVeryShortBestSentenceIsJoinedWithTheNextOne() {
        String text = "Roots matter. They guard boundaries of consistency.";

        SpanNarrower.Range range = SpanNarrower.narrow("Roots", text);

        assertThat(text.substring(range.start(), range.end())).isEqualTo(text);
    }

    @Test
    void accentsAndCaseAreFolded() {
        String text = "Le Café est fermé. Rien de plus.";

        SpanNarrower.Range range = SpanNarrower.narrow("CAFE", text);

        assertThat(text.substring(range.start(), range.end())).startsWith("Le Café");
    }

    private static String narrowed(String claim, String text) {
        SpanNarrower.Range range = SpanNarrower.narrow(claim, text);
        return text.substring(range.start(), range.end());
    }

    @Test
    void aSentenceBrokenOverSeveralPdfLinesIsTakenWhole() {
        String text = "Intro sentence here.\nA good design balances the engineering concerns of semantics,\n"
                + "correctness, completeness, robustness, and performance in every layer.\nClosing remark.";

        String span = narrowed("The design balances engineering concerns of semantics, correctness, completeness, robustness.",
                text);

        assertThat(span).isEqualTo("A good design balances the engineering concerns of semantics,\n"
                + "correctness, completeness, robustness, and performance in every layer.");
    }

    @Test
    void aSentenceBrokenOverAPageBreakIsTakenWhole() {
        String text = "Earlier text ends here.\nThe repository hides persistence details from the domain and\n"
                + "returns aggregates by identity.\nNext.";

        assertThat(narrowed("The repository hides persistence details and returns aggregates by identity", text))
                .isEqualTo("The repository hides persistence details from the domain and\nreturns aggregates by identity.");
    }

    @Test
    void aHeadingLineIsNotGluedToTheSentenceAfterIt() {
        String text = "Aggregates\nThe aggregate root guards the consistency boundary of the whole aggregate.";

        assertThat(narrowed("aggregate root consistency boundary", text))
                .isEqualTo("The aggregate root guards the consistency boundary of the whole aggregate.");
    }

    @Test
    void aBlankLineAndAListMarkerEndASentence() {
        String text = "Roots guard consistency boundaries without exception\n\nEntities carry identity across all of their states.\n"
                + "- Value objects carry no identity at all";

        assertThat(narrowed("entities carry identity", text)).isEqualTo("Entities carry identity across all of their states.");
        assertThat(narrowed("value objects carry identity", text)).isEqualTo("- Value objects carry no identity at all");
    }

    @Test
    void aNeighbouringSentenceThatCarriesMoreOfTheClaimJoinsTheSpan() {
        String text = "Aggregates enforce invariants inside their boundary. Repositories load whole aggregates by identity. "
                + "Unrelated closing sentence about winter.";

        assertThat(narrowed("Aggregates enforce invariants and repositories load whole aggregates", text))
                .isEqualTo("Aggregates enforce invariants inside their boundary. Repositories load whole aggregates by identity.");
    }
}
