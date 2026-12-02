package com.personallibrary.model.internal;

/**
 * The one gate for the text a model answers with, before any caller sees it. PostgreSQL {@code text} and {@code jsonb}
 * cannot hold U+0000, neither as the character nor as the JSON escape (backslash, u, four zeros), and a model can
 * produce either. Every consumer stores what the gateways return (titles, summaries, concepts, jsonb payloads), so
 * removing it here covers them all. The call log keeps the vendor's text unchanged ({@link PayloadText} escapes it
 * reversibly).
 */
final class ModelOutput {

    private static final String NUL_ESCAPE = "\\" + "u0000";

    private ModelOutput() {
    }

    /** Plain text: the NUL character is removed; a backslash followed by the letters u0000 is ordinary text. */
    static String text(String answer) {
        return answer == null || answer.indexOf('\0') < 0 ? answer : answer.replace("\0", "");
    }

    /**
     * An answer that is JSON: the NUL character and every NUL escape are removed. An escape is only recognised at an
     * odd backslash run, so an escaped backslash followed by u0000 is left alone.
     */
    static String json(String answer) {
        if (answer == null || answer.indexOf('\0') < 0 && !answer.contains(NUL_ESCAPE)) {
            return answer;
        }
        StringBuilder out = new StringBuilder(answer.length());
        for (int i = 0; i < answer.length(); i++) {
            char c = answer.charAt(i);
            if (c == '\0') {
                continue;
            }
            if (c == '\\' && i + 1 < answer.length()) {
                if (answer.startsWith("u0000", i + 1)) {
                    i += 5;
                } else {
                    char next = answer.charAt(++i);
                    if (next != '\0') { // a backslash and NUL together are no escape: both go
                        out.append(c).append(next);
                    }
                }
                continue;
            }
            out.append(c);
        }
        return out.toString();
    }
}
