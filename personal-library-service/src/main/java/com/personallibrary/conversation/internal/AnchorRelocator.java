package com.personallibrary.conversation.internal;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.Predicate;

import com.personallibrary.conversation.CitationAnchor;

/**
 * Finds a cited span again in the text of another generation of the book, from the {@link CitationAnchor} kept with the
 * citation. In order of trust:
 *
 * <ol>
 *   <li>the span text itself, exactly; when it occurs more than once the occurrence whose surroundings agree most with
 *       the stored context wins;</li>
 *   <li>the span text compared by letters and digits only (white space, hyphens, punctuation and line breaks are
 *       ignored), for a text that was extracted with another layout or de-hyphenation; same choice among several;</li>
 *   <li>the stored context: the text that stood just before the span and just after it, when both are found in this
 *       order and close enough to enclose a span of about the original length.</li>
 * </ol>
 *
 * Nothing found is {@code Optional.empty()}: a guess would mark text that does not support the claim.
 */
public final class AnchorRelocator {

    /** A span of a text as the range {@code [start, end)} in code points. */
    public record Found(long start, long end, Method method) {
    }

    public enum Method {
        EXACT, LETTERS, CONTEXT
    }

    /** Spans shorter than this many letters and digits are too common to be found by the second and third rule. */
    static final int MIN_LETTERS = 12;
    private static final int CONTEXT_PROBE = 30;
    private static final int MAX_CANDIDATES = 64;
    /** Agreeing surroundings of fewer characters than this (summed before and after) do not tell two places apart. */
    static final int MIN_CONTEXT_SCORE = 8;

    private AnchorRelocator() {
    }

    public static Optional<Found> find(String text, CitationAnchor anchor) {
        return find(text, anchor, null);
    }

    /**
     * @param onCitedPages tells whether a found span lies on the pages the citation was made on; it breaks a tie between
     *                     equally good places and is never used to accept a place that the text itself does not support.
     *                     May be null.
     */
    public static Optional<Found> find(String text, CitationAnchor anchor, Predicate<Found> onCitedPages) {
        if (anchor == null || anchor.text() == null || anchor.text().isBlank() || text == null || text.isEmpty()) {
            return Optional.empty();
        }
        Optional<Found> exact = choose(text, exactCandidates(text, anchor), Method.EXACT, onCitedPages);
        if (exact.isPresent() || hasCandidates(exactCandidates(text, anchor))) {
            return exact; // several equally good places that cannot be told apart: not located, never guessed
        }
        Letters letters = Letters.of(text);
        String wanted = Letters.of(anchor.text()).folded;
        if (wanted.length() >= MIN_LETTERS) {
            List<int[]> candidates = letterCandidates(letters, wanted, anchor);
            if (!candidates.isEmpty()) {
                return choose(text, candidates, Method.LETTERS, onCitedPages);
            }
        }
        return byContext(letters, wanted.length(), anchor).map(r -> found(text, new int[] {r[0], r[1]}, Method.CONTEXT));
    }

    private static boolean hasCandidates(List<int[]> candidates) {
        return !candidates.isEmpty();
    }

    /** Candidates are {@code {start, end, score}} in UTF-16 units. */
    private static Optional<Found> choose(String text, List<int[]> candidates, Method method,
            Predicate<Found> onCitedPages) {
        if (candidates.isEmpty()) {
            return Optional.empty();
        }
        if (candidates.size() == 1) {
            return Optional.of(found(text, candidates.get(0), method));
        }
        int best = candidates.stream().mapToInt(c -> c[2]).max().orElse(0);
        List<int[]> pool = best >= MIN_CONTEXT_SCORE ? candidates.stream().filter(c -> c[2] == best).toList()
                : candidates;
        if (pool.size() == 1) {
            return Optional.of(found(text, pool.get(0), method));
        }
        if (onCitedPages == null) {
            return Optional.empty();
        }
        List<Found> onPages = pool.stream().map(c -> found(text, c, method)).filter(onCitedPages).toList();
        return onPages.size() == 1 ? Optional.of(onPages.get(0)) : Optional.empty();
    }

    private static Found found(String text, int[] range, Method method) {
        return new Found(text.codePointCount(0, range[0]), text.codePointCount(0, range[1]), method);
    }

    private static List<int[]> exactCandidates(String text, CitationAnchor anchor) {
        List<int[]> hits = new ArrayList<>();
        for (int at = text.indexOf(anchor.text()); at >= 0 && hits.size() < MAX_CANDIDATES;
                at = text.indexOf(anchor.text(), at + 1)) {
            int end = at + anchor.text().length();
            int score = commonSuffix(text.substring(Math.max(0, at - anchor.before().length()), at), anchor.before())
                    + commonPrefix(text.substring(end, Math.min(text.length(), end + anchor.after().length())),
                            anchor.after());
            hits.add(new int[] {at, end, score});
        }
        return hits;
    }

    private static List<int[]> letterCandidates(Letters letters, String wanted, CitationAnchor anchor) {
        String before = Letters.of(anchor.before()).folded;
        String after = Letters.of(anchor.after()).folded;
        List<int[]> hits = new ArrayList<>();
        for (int at = letters.folded.indexOf(wanted); at >= 0 && hits.size() < MAX_CANDIDATES;
                at = letters.folded.indexOf(wanted, at + 1)) {
            int end = at + wanted.length();
            int score = commonSuffix(letters.folded.substring(Math.max(0, at - before.length()), at), before)
                    + commonPrefix(letters.folded.substring(end, Math.min(letters.folded.length(),
                            end + after.length())), after);
            int[] range = letters.original(at, end);
            hits.add(new int[] {range[0], range[1], score});
        }
        return hits;
    }
    private static Optional<int[]> byContext(Letters letters, int spanLetters, CitationAnchor anchor) {
        String before = Letters.of(anchor.before()).folded;
        String after = Letters.of(anchor.after()).folded;
        if (before.length() < CONTEXT_PROBE || after.length() < CONTEXT_PROBE) {
            return Optional.empty();
        }
        String head = before.substring(before.length() - CONTEXT_PROBE);
        String tail = after.substring(0, CONTEXT_PROBE);
        int open = letters.folded.indexOf(head);
        if (open < 0 || letters.folded.indexOf(head, open + 1) >= 0) {
            return Optional.empty(); // absent or ambiguous
        }
        int from = open + head.length();
        int close = letters.folded.indexOf(tail, from);
        if (close < 0) {
            return Optional.empty();
        }
        int length = close - from;
        if (length <= 0 || Math.abs(length - spanLetters) > Math.max(40, spanLetters / 3)) {
            return Optional.empty();
        }
        return Optional.of(letters.original(from, close));
    }

    private static int commonSuffix(String a, String b) {
        int n = 0;
        while (n < a.length() && n < b.length() && a.charAt(a.length() - 1 - n) == b.charAt(b.length() - 1 - n)) {
            n++;
        }
        return n;
    }

    private static int commonPrefix(String a, String b) {
        int n = 0;
        while (n < a.length() && n < b.length() && a.charAt(n) == b.charAt(n)) {
            n++;
        }
        return n;
    }

    /** The letters and digits of a text, in order, with the position of each in the text. */
    private static final class Letters {
        final String folded;
        private final int[] positions;
        private static final String CLOSING = ".!?…\"\u0027\u201d\u2019)]";
        private final String original;
        private final int length;

        private Letters(String folded, int[] positions, String original) {
            this.folded = folded;
            this.positions = positions;
            this.original = original;
            this.length = original.length();
        }

        static Letters of(String text) {
            StringBuilder out = new StringBuilder(text.length());
            int[] at = new int[text.length()];
            for (int i = 0; i < text.length(); i++) {
                char c = text.charAt(i);
                if (Character.isLetterOrDigit(c)) {
                    at[out.length()] = i;
                    out.append(c);
                }
            }
            return new Letters(out.toString(), at, text);
        }

        /** The range of the original text from the first letter at {@code from} to the last one before {@code to}. */
        int[] original(int from, int to) {
            int end = Math.min(length, positions[to - 1] + 1);
            while (end < original.length() && CLOSING.indexOf(original.charAt(end)) >= 0) {
                end++; // the full stop and the closing quote of the last word belong to the span
            }
            return new int[] {positions[from], end};
        }
    }
}
