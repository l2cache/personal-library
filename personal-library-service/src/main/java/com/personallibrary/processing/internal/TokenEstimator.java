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
        int divisor = 4;
        for (int i = 0; i < text.length(); ) {
            int cp = text.codePointAt(i);
            i += Character.charCount(cp);
            if (isCjk(cp)) {
                tokens += endRun(run, divisor) + 1;
                run = 0;
            } else if (Character.isLetterOrDigit(cp)) {
                int d = divisorOf(cp);
                if (run > 0 && d != divisor) {
                    tokens += endRun(run, divisor);
                    run = 0;
                }
                divisor = d;
                run++;
            } else {
                tokens += endRun(run, divisor);
                run = 0;
                if (!Character.isWhitespace(cp) && !Character.isISOControl(cp)) {
                    tokens++;
                }
            }
        }
        return tokens + endRun(run, divisor);
    }

    /** Characters per token of a letter: Latin and digits 4, other alphabets 2, scripts of one token a character 1. */
    private static int divisorOf(int cp) {
        if (cp < 0x250) {
            return 4;
        }
        Character.UnicodeScript script = Character.UnicodeScript.of(cp);
        return switch (script) {
            case LATIN -> 4;
            case THAI, LAO, KHMER, MYANMAR, TIBETAN -> 1;
            default -> Character.isDigit(cp) ? 4 : 2;
        };
    }

    private static int endRun(int run, int divisor) {
        return run == 0 ? 0 : (run + divisor - 1) / divisor;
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
