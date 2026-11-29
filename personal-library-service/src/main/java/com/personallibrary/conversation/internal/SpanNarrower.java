package com.personallibrary.conversation.internal;

import java.text.Normalizer;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Narrows a passage to the part that supports one claim: the sentence of the passage that shares the most words with
 * the claim (words of four letters or more, folded); two sentences when the best one is very short. A passage that shares
 * no word with the claim stays whole: the citation then points at all of it rather than at a guess.
 */
final class SpanNarrower {

    /** The range {@code [start, end)} of the text it was asked about, in UTF-16 units. */
    record Range(int start, int end) {
    }

    private static final Pattern WORD = Pattern.compile("[\\p{L}\\p{N}]{4,}");
    private static final int SHORT_SENTENCE = 40;

    private SpanNarrower() {
    }

    /** Never null; the whole text when it cannot be narrowed. */
    static Range narrow(String claim, String text) {
        Range whole = new Range(0, text.length());
        if (claim == null || text.isBlank()) {
            return whole;
        }
        Set<String> wanted = words(claim);
        if (wanted.isEmpty()) {
            return whole;
        }
        List<Sentences.Span> sentences = Sentences.split(text).stream()
                .filter(s -> Sentences.hasLetters(s.of(text))).toList();
        int best = -1;
        int bestScore = 0;
        for (int i = 0; i < sentences.size(); i++) {
            Set<String> have = words(sentences.get(i).of(text));
            int score = 0;
            for (String word : wanted) {
                if (have.contains(word)) {
                    score++;
                }
            }
            if (score > bestScore) {
                best = i;
                bestScore = score;
            }
        }
        if (best < 0) {
            return whole;
        }
        int start = sentences.get(best).start();
        int end = sentences.get(best).end();
        if (end - start < SHORT_SENTENCE && best + 1 < sentences.size()) {
            end = sentences.get(best + 1).end();
        }
        return new Range(start, end);
    }

    static Set<String> words(String text) {
        String folded = Normalizer.normalize(text.toLowerCase(Locale.ROOT), Normalizer.Form.NFD)
                .replaceAll("\\p{M}+", "");
        Set<String> words = new HashSet<>();
        Matcher m = WORD.matcher(folded);
        while (m.find()) {
            words.add(m.group());
        }
        return words;
    }
}
