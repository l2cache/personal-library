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
}
