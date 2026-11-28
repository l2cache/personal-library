package com.personallibrary.processing.internal;

/**
 * A deterministic estimate of the tokens an embedding model counts in a text. No tokenizer library is involved, so
 * the same text always gives the same number on every machine: a run of letters or digits costs one token per four
 * characters (at least one), every other visible character one token, a CJK character one token. English prose
 * comes out close to the vendors' counts and code a little above, which errs on the side of smaller chunks.
 */
final class TokenEstimator {

    private TokenEstimator() {
    }

    static int estimate(String text) {
        int tokens = 0;
        int run = 0;
        for (int i = 0; i < text.length(); ) {
            int cp = text.codePointAt(i);
            i += Character.charCount(cp);
            if (isCjk(cp)) {
                tokens += endRun(run) + 1;
                run = 0;
            } else if (Character.isLetterOrDigit(cp)) {
                run++;
            } else {
                tokens += endRun(run);
                run = 0;
                if (!Character.isWhitespace(cp) && !Character.isISOControl(cp)) {
                    tokens++;
                }
            }
        }
        return tokens + endRun(run);
    }

    private static int endRun(int run) {
        return run == 0 ? 0 : (run + 3) / 4;
    }

    private static boolean isCjk(int cp) {
        if (cp < 0x2E80) {
            return false;
        }
        Character.UnicodeScript script = Character.UnicodeScript.of(cp);
        return script == Character.UnicodeScript.HAN || script == Character.UnicodeScript.HIRAGANA
                || script == Character.UnicodeScript.KATAKANA || script == Character.UnicodeScript.HANGUL;
    }
}
