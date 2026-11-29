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
    /** A neighbouring sentence joins the span when it holds at least this many words of the claim that it lacks. */
    private static final int MIN_NEW_WORDS = 2;
    /** The span is a quotation: it does not grow beyond this many characters. */
    private static final int MAX_SPAN = 700;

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
        List<Sentences.Span> sentences = Sentences.splitBookText(text).stream()
                .filter(s -> Sentences.hasLetters(s.of(text))).toList();
        int best = -1;
        int bestScore = 0;
        List<Set<String>> shared = new java.util.ArrayList<>();
        for (int i = 0; i < sentences.size(); i++) {
            Set<String> have = new HashSet<>(words(sentences.get(i).of(text)));
            have.retainAll(wanted);
            shared.add(have);
            if (have.size() > bestScore) {
                best = i;
                bestScore = have.size();
            }
        }
        if (best < 0) {
            return whole;
        }
        int first = best;
        int last = best;
        Set<String> covered = new HashSet<>(shared.get(best));
        int start = sentences.get(best).start();
        int end = sentences.get(best).end();
        if (end - start < SHORT_SENTENCE && best + 1 < sentences.size()) {
            last = best + 1;
            covered.addAll(shared.get(last));
            end = sentences.get(last).end();
        }
        // a claim often rests on two neighbouring sentences: take a neighbour that carries words of the claim the span
        // does not have yet, as long as the span stays a quotation
        boolean grown = true;
        while (grown) {
            grown = false;
            for (int candidate : new int[] {last + 1, first - 1}) {
                if (candidate < 0 || candidate >= sentences.size()) {
                    continue;
                }
                Set<String> added = new HashSet<>(shared.get(candidate));
                added.removeAll(covered);
                int from = Math.min(start, sentences.get(candidate).start());
                int to = Math.max(end, sentences.get(candidate).end());
                if (added.size() >= MIN_NEW_WORDS && to - from <= MAX_SPAN) {
                    covered.addAll(added);
                    start = from;
                    end = to;
                    first = Math.min(first, candidate);
                    last = Math.max(last, candidate);
                    grown = true;
                    break;
                }
            }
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
