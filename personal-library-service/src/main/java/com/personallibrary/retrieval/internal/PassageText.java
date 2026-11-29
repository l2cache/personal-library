package com.personallibrary.retrieval.internal;

import java.util.List;

import com.personallibrary.retrieval.Passage;

/** Joins the text of adjacent chunks without repeating what they share. */
final class PassageText {

    private PassageText() {
    }

    /**
     * The text of chunks that follow each other in one section. A chunk starts with an overlap, a repeat of the end of
     * the chunk before it ({@code coreStart - charStart} code points); that repeat is dropped. Chunk text leaves out
     * page headers and footers while offsets do not, so the repeat is found by comparing the end of the text so far with
     * the start of the next chunk, not by counting characters. When no repeat is found (nothing to compare) the texts
     * are joined whole.
     */
    static String join(List<Passage> chunks) {
        StringBuilder text = new StringBuilder(chunks.get(0).text());
        for (int i = 1; i < chunks.size(); i++) {
            Passage next = chunks.get(i);
            long overlap = next.coreStart() - next.charStart();
            String t = next.text();
            int k = overlap > 0 ? shared(text, t, (int) Math.min(overlap + 8, t.length())) : 0;
            if (k > 0) {
                text.append(t, k, t.length());
            } else {
                text.append('\n').append(t);
            }
        }
        return text.toString();
    }

    /** The longest {@code k <= max} such that {@code text} ends with the first {@code k} characters of {@code next}. */
    private static int shared(CharSequence text, String next, int max) {
        for (int k = Math.min(max, text.length()); k >= 1; k--) {
            if (k < 10 && k != next.length()) {
                return 0;
            }
            boolean same = true;
            for (int i = 0; i < k && same; i++) {
                same = text.charAt(text.length() - k + i) == next.charAt(i);
            }
            if (same) {
                return k;
            }
        }
        return 0;
    }
}
