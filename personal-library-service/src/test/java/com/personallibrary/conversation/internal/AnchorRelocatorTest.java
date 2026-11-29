package com.personallibrary.conversation.internal;

import static org.assertj.core.api.Assertions.assertThat;

import com.personallibrary.conversation.CitationAnchor;
import com.personallibrary.conversation.internal.AnchorRelocator.Method;

import org.junit.jupiter.api.Test;

class AnchorRelocatorTest {

    private static final String SPAN = "The aggregate root guards the consistency boundary of the aggregate.";

    private static CitationAnchor anchor(String before, String span, String after) {
        return new CitationAnchor(span, before, after, "hash");
    }

    private static String slice(String text, AnchorRelocator.Found found) {
        return text.substring(text.offsetByCodePoints(0, (int) found.start()), text.offsetByCodePoints(0, (int) found.end()));
    }

    @Test
    void theSpanIsFoundExactlyWhereItMoved() {
        String text = "Preface text that was not there before. " + "Another long preface sentence goes here. " + SPAN
                + " What follows is new text.";

        var found = AnchorRelocator.find(text, anchor("before ", SPAN, " after")).orElseThrow();

        assertThat(found.method()).isEqualTo(Method.EXACT);
        assertThat(slice(text, found)).isEqualTo(SPAN);
    }

    @Test
    void whenTheSpanOccursTwiceTheContextChoosesTheOccurrence() {
        String first = "Entities have identity. " + SPAN + " Value objects have none.";
        String second = "Services are stateless. " + SPAN + " Factories build aggregates.";
        String text = first + "\n" + second;

        var found = AnchorRelocator.find(text, anchor("Services are stateless. ", SPAN, " Factories build aggregates."))
                .orElseThrow();

        assertThat(found.start()).isEqualTo(text.indexOf("Services") + "Services are stateless. ".length());
    }

    @Test
    void aDifferentLayoutOfTheSameWordsIsFoundByItsLettersAndDigits() {
        String text = "Intro.\nThe aggregate root guards the consis-\ntency boundary of the  aggregate.\nOutro.";

        var found = AnchorRelocator.find(text, anchor("", SPAN, "")).orElseThrow();

        assertThat(found.method()).isEqualTo(Method.LETTERS);
        assertThat(slice(text, found)).isEqualTo("The aggregate root guards the consis-\ntency boundary of the  aggregate.");
    }

    @Test
    void aSpanThatChangedIsFoundBetweenItsContext() {
        String before = "Entities are defined by their identity and they live through many different states over time. ";
        String after = " Repositories load and store whole aggregates and nothing smaller than an aggregate at once.";
        String changed = "The aggregate root guards the consistency border of the aggregate always.";
        String text = "Start. " + before + changed + after + " End.";

        var found = AnchorRelocator.find(text, anchor(before, SPAN, after)).orElseThrow();

        assertThat(found.method()).isEqualTo(Method.CONTEXT);
        assertThat(slice(text, found)).isEqualTo(changed);
    }

    @Test
    void nothingIsGuessedWhenTheSpanAndItsContextAreGone() {
        String text = "A completely different book about gardens, quokkas and lighthouses by the sea shore.";

        assertThat(AnchorRelocator.find(text, anchor("Entities are defined by their identity and they live through many "
                + "different states over time. ", SPAN, " Repositories load and store whole aggregates and more."))).isEmpty();
        assertThat(AnchorRelocator.find("", anchor("", SPAN, ""))).isEmpty();
        assertThat(AnchorRelocator.find(text, null)).isEmpty();
    }

    @Test
    void aShortSpanIsOnlyFoundExactly() {
        String text = "Roots. The  r o o t s here.";

        assertThat(AnchorRelocator.find(text, anchor("", "roots here", "")).isPresent()).isFalse();
    }

    @Test
    void positionsAreCodePointsAlsoAfterCharactersOutsideTheBmp() {
        String text = "\uD835\uDD38\uD835\uDD39 lead-in text. " + SPAN;

        var found = AnchorRelocator.find(text, anchor("", SPAN, "")).orElseThrow();

        assertThat(found.start()).isEqualTo(text.codePointCount(0, text.indexOf(SPAN)));
        assertThat(slice(text, found)).isEqualTo(SPAN);
    }

    @Test
    void theSameSentenceInTwoChaptersWithNothingToTellThemApartIsNotLocated() {
        String text = "Chapter one. " + SPAN + " Chapter two. " + SPAN + " The end.";

        // no context of the anchor agrees with either place, and no page is known: never the first one
        assertThat(AnchorRelocator.find(text, anchor("", SPAN, ""))).isEmpty();
        assertThat(AnchorRelocator.find(text, anchor("unrelated words that are not here", SPAN, "nor here"))).isEmpty();
    }

    @Test
    void theCitedPagesBreakATieBetweenEquallyGoodPlaces() {
        String text = "Chapter one. " + SPAN + " Chapter two. " + SPAN + " The end.";
        int second = text.lastIndexOf(SPAN);

        var found = AnchorRelocator.find(text, anchor("", SPAN, ""), f -> f.start() >= text.indexOf("Chapter two"))
                .orElseThrow();

        assertThat(found.start()).isEqualTo(second);
        // when the pages fit both places, still no guess
        assertThat(AnchorRelocator.find(text, anchor("", SPAN, ""), f -> true)).isEmpty();
        assertThat(AnchorRelocator.find(text, anchor("", SPAN, ""), f -> false)).isEmpty();
    }

    @Test
    void aShortSpanThatOccursTwiceNeedsItsPagesToo() {
        String text = "Roots are special. Entities carry identity. Roots are special. Values carry none.";

        assertThat(AnchorRelocator.find(text, anchor("", "Roots are special.", ""))).isEmpty();
        assertThat(AnchorRelocator.find(text, anchor("", "Roots are special.", ""), f -> f.start() > 20).orElseThrow()
                .start()).isEqualTo(text.lastIndexOf("Roots are special."));
    }

    @Test
    void contextThatAgreesPicksTheRightOfTwoLetterMatches() {
        String a = "Alpha context before the thing. " + SPAN.replace(" ", "  ") + " alpha context after it.";
        String b = "Beta context before the thing. " + SPAN.replace(" ", "  ") + " beta context after it.";
        String text = a + "\n" + b;

        var found = AnchorRelocator.find(text, anchor("Beta context before the thing. ", SPAN, " beta context after it."))
                .orElseThrow();

        assertThat(found.method()).isEqualTo(Method.LETTERS);
        assertThat(found.start()).isGreaterThan(a.length());
    }
}
