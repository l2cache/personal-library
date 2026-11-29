package com.personallibrary.conversation.internal;

import java.util.List;

/**
 * An answer as the model wrote it, read by {@link CitationMarkerParser}: the cleaned text, the valid citation markers
 * in order and the sentences with what each cites.
 *
 * @param text          the answer after unknown labels were dropped and {@code <gk>} and {@code <app>} spans were balanced
 * @param markers       the markers of the cleaned text; marker n is citation n
 * @param unknownLabels labels the model cited that were not given to it ({@code P9}), in order of appearance
 */
public record ParsedAnswer(String text, List<Marker> markers, List<AnswerSentence> sentences, List<String> unknownLabels) {

    /** @param position index of the marker in {@code text}; @param sentence index of the sentence that holds it */
    public record Marker(int ordinal, String label, int position, int sentence) {
    }

    /**
     * @param text            the sentence as it is in the answer, with markers
     * @param claim           what it says: no markers, no tags, one space between words
     * @param labels          the distinct passages it cites, in order
     * @param generalKnowledge everything in it that is not a marker is inside a {@code <gk>} span
     * @param applied          everything in it that is not a marker is inside an {@code <app>} span: the answer's own
     *                         application of the books to the owner's problem
     */
    public record AnswerSentence(int index, int start, int end, String text, String claim, List<String> labels,
            boolean generalKnowledge, boolean applied) {
    }
}
