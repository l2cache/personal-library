package com.personallibrary.conversation.internal;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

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

    private AnchorRelocator() {
    }

    public static Optional<Found> find(String text, CitationAnchor anchor) {
        if (anchor == null || anchor.text() == null || anchor.text().isBlank() || text == null || text.isEmpty()) {
            return Optional.empty();
        }
        Optional<int[]> exact = exact(text, anchor);
        if (exact.isPresent()) {
            return Optional.of(found(text, exact.get(), Method.EXACT));
        }
        Letters letters = Letters.of(text);
        String wanted = Letters.of(anchor.text()).folded;
        if (wanted.length() >= MIN_LETTERS) {
            Optional<int[]> byLetters = byLetters(letters, wanted, anchor);
            if (byLetters.isPresent()) {
                return Optional.of(found(text, byLetters.get(), Method.LETTERS));
            }
        }
        return byContext(letters, wanted.length(), anchor).map(r -> found(text, r, Method.CONTEXT));
    }

    private static Found found(String text, int[] range, Method method) {
        return new Found(text.codePointCount(0, range[0]), text.codePointCount(0, range[1]), method);
    }

    private static Optional<int[]> exact(String text, CitationAnchor anchor) {
        List<int[]> hits = new ArrayList<>();
        for (int at = text.indexOf(anchor.text()); at >= 0 && hits.size() < MAX_CANDIDATES;
                at = text.indexOf(anchor.text(), at + 1)) {
            hits.add(new int[] {at, at + anchor.text().length()});
        }
        if (hits.isEmpty()) {
            return Optional.empty();
        }
        int[] best = hits.get(0);
        int bestScore = -1;
        for (int[] hit : hits) {
            int score = commonSuffix(text.substring(Math.max(0, hit[0] - anchor.before().length()), hit[0]),
                    anchor.before()) + commonPrefix(text.substring(hit[1],
                            Math.min(text.length(), hit[1] + anchor.after().length())), anchor.after());
            if (score > bestScore) {
                best = hit;
                bestScore = score;
            }
        }
        return Optional.of(best);
    }

    private static Optional<int[]> byLetters(Letters letters, String wanted, CitationAnchor anchor) {
        List<Integer> hits = new ArrayList<>();
        for (int at = letters.folded.indexOf(wanted); at >= 0 && hits.size() < MAX_CANDIDATES;
                at = letters.folded.indexOf(wanted, at + 1)) {
            hits.add(at);
        }
        if (hits.isEmpty()) {
            return Optional.empty();
        }
        String before = Letters.of(anchor.before()).folded;
        String after = Letters.of(anchor.after()).folded;
        int best = hits.get(0);
        int bestScore = -1;
        for (int at : hits) {
            int end = at + wanted.length();
            int score = commonSuffix(letters.folded.substring(Math.max(0, at - before.length()), at), before)
                    + commonPrefix(letters.folded.substring(end, Math.min(letters.folded.length(),
                            end + after.length())), after);
            if (score > bestScore) {
                best = at;
                bestScore = score;
            }
        }
        return Optional.of(letters.original(best, best + wanted.length()));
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
