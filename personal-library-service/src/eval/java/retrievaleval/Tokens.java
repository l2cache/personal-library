package retrievaleval;

/**
 * The one token estimate of the evaluation: the dry run, the worst-case reservation against the spend cap and the
 * report all use it, so they cannot disagree. It is deliberately high: three characters to a token for text in the
 * Latin alphabet, two for text that is mostly in another script (Cyrillic, Greek, CJK and so on, which tokenise to far
 * more tokens per character). An estimate that is too high only reserves more of the cap than a call uses.
 */
final class Tokens {

    /** More than this share of the letters outside the Latin script makes a text "non-Latin". */
    static final double NON_LATIN_SHARE = 0.5;

    private Tokens() {
    }

    static long estimate(String text) {
        if (text == null || text.isEmpty()) {
            return 0;
        }
        return estimate(text.length(), nonLatin(text));
    }

    /** For a text whose length is known and whose script is the caller's. */
    static long estimate(long characters, boolean nonLatin) {
        return (characters + (nonLatin ? 1 : 2)) / (nonLatin ? 2 : 3);
    }

    /** True when more than {@link #NON_LATIN_SHARE} of the letters are outside the Latin script. */
    static boolean nonLatin(String text) {
        long letters = 0;
        long other = 0;
        for (int i = 0; i < text.length(); ) {
            int cp = text.codePointAt(i);
            i += Character.charCount(cp);
            if (Character.isLetter(cp)) {
                letters++;
                if (Character.UnicodeScript.of(cp) != Character.UnicodeScript.LATIN
                        && Character.UnicodeScript.of(cp) != Character.UnicodeScript.COMMON) {
                    other++;
                }
            }
        }
        return letters > 0 && other > letters * NON_LATIN_SHARE;
    }
}
