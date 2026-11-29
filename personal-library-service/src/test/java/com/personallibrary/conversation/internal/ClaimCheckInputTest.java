package com.personallibrary.conversation.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.personallibrary.model.CallContext;
import com.personallibrary.model.DecisionAnswer;
import com.personallibrary.model.DecisionCall;
import com.personallibrary.model.DecisionOutcome;
import com.personallibrary.model.TokenUsage;

import org.junit.jupiter.api.Test;

/**
 * What the strict-mode claim check is given, with the real first draft of an answer from the owner's call log
 * ({@code fixtures/claim-check/builder-dsl-first-draft.md}, the model's own words; the passages are generated here).
 * The three causes of the flags of the first check that were found there: the passages were cut shorter than the answer
 * saw them, an ellipsis inside a code phrase ended a sentence, and a sentence that refers to the one before it was judged
 * alone. The fourth cause (a label after a run of sentences) is the model's writing and stays flagged.
 */
class ClaimCheckInputTest {

    private static final Set<String> LABELS = Set.of("P1", "P2", "P3", "P4", "P5", "P6");

    private static String draft() throws IOException {
        try (var in = ClaimCheckInputTest.class.getResourceAsStream("/fixtures/claim-check/builder-dsl-first-draft.md")) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    /** The claim check as it is asked, capturing what the decision is given. */
    private static final class Capture {
        DecisionCall call;

        ClaimSupport support() {
            return new ClaimSupport(request -> {
                call = request;
                Map<String, DecisionAnswer> answers = new LinkedHashMap<>();
                @SuppressWarnings("unchecked")
                List<Map<String, Object>> sentences = (List<Map<String, Object>>) request.variables().get("sentences");
                for (Map<String, Object> sentence : sentences) {
                    answers.put("substantive#" + sentence.get("key"), new DecisionAnswer.YesNo(0.9, true));
                    answers.put("supported#" + sentence.get("key"), new DecisionAnswer.YesNo(0.9, true));
                }
                return new DecisionOutcome(null, List.of(), null, "stub", 1, null, TokenUsage.NONE, 0, answers, Map.of());
            });
        }

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> passages() {
            return (List<Map<String, Object>>) call.variables().get("passages");
        }

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> sentences() {
            return (List<Map<String, Object>>) call.variables().get("sentences");
        }
    }

    private static Map<String, Object> passage(String label, String text) {
        return Map.of("label", label, "header", "Book; Chapter", "text", text);
    }

    private static String filler(int chars) {
        StringBuilder text = new StringBuilder();
        while (text.length() < chars) {
            text.append("The lambda runs in the context of a receiver object. ");
        }
        return text.substring(0, chars);
    }

    @Test
    void thePassagesTheCheckSeesAreWhatTheAnswerSawNotTheirFirstFourThousandCharacters() {
        // P1 of the real answer was 5,547 characters long; the caution that the cited claims come from ("we can't prevent
        // a call to println()") stood after the 4,000th character, where the check used to cut it
        String tail = "A word of caution: Kotlin may bind a function that is present in the lexical scope outside of the "
                + "other implicit receivers. As an example, we can't prevent a call to println() from within the lambda.";
        String text = filler(5547 - tail.length()) + tail;
        assertThat(text).hasSize(5547);
        ParsedAnswer answer = CitationMarkerParser.parse(
                "- As an example, a call to println() from within the lambda cannot be prevented [P1].", LABELS, false);
        Capture capture = new Capture();

        ClaimSupport.Result result = capture.support().check(answer, List.of(passage("P1", text)),
                new CallContext(null, "answer.support-check", null, null, null, null));

        assertThat(capture.passages()).hasSize(1);
        assertThat((String) capture.passages().get(0).get("text")).isEqualTo(text).endsWith("from within the lambda.");
        assertThat(result.reason()).isNull();
    }

    @Test
    void whenTooManyPassagesForOneRequestAreGivenTheCheckSaysThatItShortenedThem() {
        List<Map<String, Object>> passages = new ArrayList<>();
        for (int i = 1; i <= 20; i++) {
            passages.add(passage("P" + i, filler(AnswerComposer.PASSAGE_PROMPT_CHARS)));
        }
        ParsedAnswer answer = CitationMarkerParser.parse("The lambda runs in a receiver context [P1].",
                Set.of("P1"), false);
        Capture capture = new Capture();

        ClaimSupport.Result result = capture.support().check(answer, passages,
                new CallContext(null, "answer.support-check", null, null, null, null));

        assertThat(capture.passages()).allSatisfy(p -> assertThat(((String) p.get("text")).length())
                .isLessThanOrEqualTo(ClaimSupport.STATE_CHARS / 20));
        assertThat(result.reason()).contains("20 passages were shortened");
    }

    @Test
    void anEllipsisInsideACodePhraseDoesNotEndTheSentence() throws IOException {
        ParsedAnswer answer = CitationMarkerParser.parse(draft(), LABELS, false);

        List<String> claims = answer.sentences().stream().map(ParsedAnswer.AnswerSentence::claim).toList();

        assertThat(claims).contains("- The build { ... } example is a builder-style DSL.");
        assertThat(claims).noneMatch(c -> c.equals("} example is a builder-style DSL."));
        assertThat(claims).noneMatch(c -> c.equals("- The build { ..."));
    }

    @Test
    void anEllipsisBeforeACapitalLetterStillEndsTheSentence() {
        List<String> claims = CitationMarkerParser.parse("He trailed off... Then he spoke. And f(a, ..., z) stays.",
                LABELS, false).sentences().stream().map(ParsedAnswer.AnswerSentence::claim).toList();

        assertThat(claims).containsExactly("He trailed off...", "Then he spoke.", "And f(a, ..., z) stays.");
    }

    @Test
    void aSentenceIsGivenTheSentenceBeforeItInTheSameListItemAndNothingAcrossLines() throws IOException {
        ParsedAnswer answer = CitationMarkerParser.parse(draft(), LABELS, false);
        Capture capture = new Capture();

        capture.support().check(answer, List.of(passage("P1", "text"), passage("P4", "text")),
                new CallContext(null, "answer.support-check", null, null, null, null));

        Map<String, String> contextOf = new LinkedHashMap<>();
        capture.sentences().forEach(s -> contextOf.put((String) s.get("text"), (String) s.get("context")));
        assertThat(contextOf.get("The lambda passed to task() has CommandContext as its receiver."))
                .isEqualTo("- A nested lambda gets its own receiver.");
        assertThat(contextOf.get("- A nested lambda gets its own receiver.")).isEqualTo("none");
        assertThat(contextOf.get("The same call then fails to compile.")).startsWith("- Marking the receiver classes");
    }

    @Test
    void aRunOfSentencesWithOneLabelAtItsEndLeavesTheEarlierSentencesUncited() throws IOException {
        // the answer's own habit ("A. B [P4]") is not forgiven by the check: the label covers the sentence it follows
        ParsedAnswer answer = CitationMarkerParser.parse(draft(), LABELS, false);

        Map<String, List<String>> labelsOf = new LinkedHashMap<>();
        answer.sentences().forEach(s -> labelsOf.put(s.claim(), s.labels()));

        assertThat(labelsOf.get("- build() creates a Config instance, runs the lambda with it as the receiver, and prints the result."))
                .isEmpty();
        assertThat(labelsOf.get("This can be shortened to Config().apply(block).")).containsExactly("P4");
    }

    @Test
    void aSentenceWhoseNeighbourIsSupportedButWhichIsNotItselfIsFlaggedAndTheNeighbourIsNotEvidence() {
        ParsedAnswer answer = CitationMarkerParser.parse(
                "A nested lambda gets its own receiver [P1]. The same call then fails to compile [P2].", LABELS, false);
        List<Map<String, Object>>[] seen = new List[1];
        ClaimSupport support = new ClaimSupport(request -> {
            @SuppressWarnings("unchecked")
            List<Map<String, Object>> sentences = (List<Map<String, Object>>) request.variables().get("sentences");
            seen[0] = sentences;
            Map<String, DecisionAnswer> answers = new LinkedHashMap<>();
            for (Map<String, Object> sentence : sentences) {
                boolean supported = !String.valueOf(sentence.get("text")).startsWith("The same call");
                answers.put("substantive#" + sentence.get("key"), new DecisionAnswer.YesNo(0.9, true));
                answers.put("supported#" + sentence.get("key"), new DecisionAnswer.YesNo(supported ? 0.9 : 0.1, supported));
            }
            return new DecisionOutcome(null, List.of(), null, "stub", 1, null, TokenUsage.NONE, 0, answers, Map.of());
        });

        ClaimSupport.Result result = support.check(answer, List.of(passage("P1", "A nested lambda gets its own receiver."),
                passage("P2", "Marking receivers is explained here.")),
                new CallContext(null, "answer.support-check", null, null, null, null));

        assertThat(result.flagged()).singleElement().satisfies(f -> assertThat(f.sentence()).startsWith("The same call"));
        Map<String, Object> judged = seen[0].get(1);
        assertThat(judged.get("cited")).isEqualTo("P2");
        // the neighbour is context: given as text, while the labels the sentence is judged by stay its own
        assertThat((String) judged.get("context")).startsWith("A nested lambda gets its own receiver");
    }

    @Test
    void ellipsisBoundaries() {
        assertThat(claims("Use f(a, ..., z) here. Next one.")).containsExactly("Use f(a, ..., z) here.", "Next one.");
        // a capital letter, a digit or a marker after an ellipsis starts a new sentence
        assertThat(claims("It trails off... Then it ends. And 2... 3 follows [P1]."))
                .containsExactly("It trails off...", "Then it ends.", "And 2...", "3 follows.");
        assertThat(claims("The text stops… [P1]. Done.")).hasSize(2);
        // an ellipsis at the end of a line ends the sentence
        assertThat(claims("It stops...\nNext line.")).containsExactly("It stops...", "Next line.");
        // the limit of the rule: a second claim that starts lower-case after an ellipsis stays in the same sentence
        assertThat(claims("The first claim is made... and the second claim follows.")).hasSize(1);
    }

    private static List<String> claims(String text) {
        return CitationMarkerParser.parse(text, LABELS, false).sentences().stream()
                .map(ParsedAnswer.AnswerSentence::claim).toList();
    }
}
