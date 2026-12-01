package com.personallibrary.shared;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Removes the opening clause of a summary that talks about the summary's own inputs ("Using only the passages
 * available, the book ..."). A summary states what the book says; what the model was given is not part of it, and the
 * prompts forbid such an opening, so this is the deterministic check behind them: the model does not always obey.
 *
 * <p>Only a leading clause is removed: one of the openers below, followed by the inputs (passages, summaries, excerpts,
 * sources, context, material, information, evidence) with at most three qualifiers ("available", "provided", "I was
 * given" ...) and ended by a comma, colon, semicolon, em or en dash, or a hyphen with whitespace on both sides (an unspaced hyphen belongs to a compound such as "context-free"). The rest of
 * the text is kept and starts with a capital
 * letter. A text that would be empty after the removal is returned unchanged. Leading markup (quote marks, emphasis) is
 * kept in place.
 */
public final class SummaryPreamble {

    private static final Pattern OPENING = Pattern.compile(
            "^(\\s*(?:[>*_#\"“]+\\s*)?)(?:(?:here is|here's)\\s+(?:a|the)\\s+summary\\s+(?:of\\s+[^,:;\\n]{1,80}?\\s+)?)?"
                    + "(?:using|based on|drawing on|working from|relying on|according to|from)\\s+"
                    + "(?:only\\s+)?(?:the\\s+|these\\s+|those\\s+|this\\s+)?(?:(?:available|provided|supplied|retrieved|given)\\s+)?"
                    + "(?:passages|summaries|excerpts|sources|context|material|information|evidence)"
                    + "(?:\\s+(?:available|provided|supplied|retrieved|given|shown|above|below|at hand|here|i have|i was given|"
                    + "i've been given|to me|only)){0,3}(?:\\s*[,:;—–]\\s*|\\s+-\\s+)",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);

    private SummaryPreamble() {
    }

    /** {@code text} without a leading clause about its own inputs; unchanged when it has none. Null is empty. */
    public static String strip(String text) {
        if (text == null) {
            return "";
        }
        Matcher m = OPENING.matcher(text);
        if (!m.find()) {
            return text;
        }
        String rest = text.substring(m.end());
        if (rest.isBlank()) {
            return text;
        }
        int first = rest.codePointAt(0);
        String capital = new String(Character.toChars(Character.toUpperCase(first)));
        return m.group(1) + capital + rest.substring(Character.charCount(first));
    }

    /** Whether {@link #strip} would change the text. */
    public static boolean hasPreamble(String text) {
        return text != null && !strip(text).equals(text);
    }
}
