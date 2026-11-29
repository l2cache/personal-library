package com.personallibrary.conversation.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import java.time.Duration;
import java.util.Set;

import org.junit.jupiter.api.Test;

/** Cutting text never splits a surrogate pair, and reading a long answer takes time proportional to its length. */
class TextsAndParserLimitsTest {

    private static final String EMOJI = "😀";

    @Test
    void aCutNeverEndsInTheMiddleOfASurrogatePair() {
        String text = "ab" + EMOJI + "cd";

        assertThat(Texts.cut(text, 3)).isEqualTo("ab");
        assertThat(Texts.cut(text, 4)).isEqualTo("ab" + EMOJI);
        assertThat(Texts.cut(text, 100)).isEqualTo(text);
        assertThat(Texts.cut(null, 3)).isNull();
    }

    @Test
    void aTailNeverStartsInTheMiddleOfASurrogatePair() {
        String text = "ab" + EMOJI + "cd";

        assertThat(Texts.tail(text, 3)).isEqualTo("cd");
        assertThat(Texts.tail(text, 4)).isEqualTo(EMOJI + "cd");
        assertThat(Texts.tail(text, 100)).isEqualTo(text);
    }

    @Test
    void aLongHistoryTurnIsCutAtACharacterNotInsideOne() {
        String text = EMOJI.repeat(AnswerComposer.HISTORY_CHARS);

        String cut = Texts.cut(text, AnswerComposer.HISTORY_CHARS);

        assertThat(cut.length()).isLessThanOrEqualTo(AnswerComposer.HISTORY_CHARS);
        assertThat(cut.codePointCount(0, cut.length())).isEqualTo(cut.length() / 2);
    }

    @Test
    void aLongAnswerIsReadInLinearTime() {
        StringBuilder text = new StringBuilder();
        for (int i = 0; i < 4000; i++) {
            text.append("Sentence number ").append(i).append(" has several words in it [P1]. ");
            if (i % 50 == 0) {
                text.append("<gk>And some general knowledge here.</gk> ");
            }
        }
        // about 250,000 characters and 4,000 sentences

        var parsed = assertTimeoutPreemptively(Duration.ofSeconds(5),
                () -> CitationMarkerParser.parse(text.toString(), Set.of("P1"), true));

        assertThat(parsed.sentences()).hasSizeGreaterThan(4000);
        assertThat(parsed.markers()).hasSize(4000);
    }
}
