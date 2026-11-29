package com.personallibrary.conversation.internal;

import java.util.regex.Pattern;

/**
 * A deterministic pre-filter of the strict-mode claim check: sentences that cannot be a claim about the subject matter
 * and are therefore not put to the {@code substantive} question, so that they are never flagged as uncited and do not
 * trigger the paid repair pass.
 *
 * <p>Only a sentence <em>without a citation</em> can be a non-claim here (a sentence that cites a passage is checked for
 * support whatever it looks like), and only one that is plainly one of:
 *
 * <ul>
 *   <li>structure: a Markdown heading, a line that is nothing but emphasised words, a Title Case line without a verb's
 *       full stop, a lead-in that ends with a colon, a question;</li>
 *   <li>how the question was interpreted: "I'm reading 'the second one' as ...", "Taking this to mean ...";</li>
 *   <li>the limits of the evidence: "The passages don't say whether ...", "None of the selected books discusses ...",
 *       "There is no mention of ... in the sources".</li>
 * </ul>
 *
 * A sentence that goes on after such an opening with a contrast or an explanation ("..., but X improves Y", "...; X is Y",
 * "..., which is Z") may carry a claim and is left to the model. Whatever is not recognised here is judged by the
 * decision, as before: this class never makes a genuine uncited claim pass.
 */
final class NonClaims {

    private static final Pattern MARKDOWN_PREFIX = Pattern.compile("^(?:#{1,6}\\s+|>\\s*|[-*+\u2022]\\s+|\\d{1,3}[.)]\\s+)+");
    private static final Pattern EMPHASIS = Pattern.compile("[*_`]+");
    /** A continuation that may state something about the subject matter. */
    private static final Pattern CONTINUES = Pattern.compile(
            "(?i)(?:;|:\\s|,\\s*(?:but|and|so|which|where|while|whereas|although|though|yet|because|since|so that)\\b"
                    + "|\\b(?:but|however|whereas|although|though|yet|which means|because|since)\\b)");

    private static final Pattern INTERPRETATION = Pattern.compile("(?i)^(?:"
            + "(?:i|we)(?:'m|\u2019m| am|'ll|\u2019ll| will| have| shall)?\\s+(?:am\\s+|will\\s+|have\\s+)?"
            + "(?:read|reading|interpret|interpreting|take|taking|understand|understanding|assume|assuming|treat|treating"
            + "|consider|considering|assumed|interpreted|taken|understood|read)\\b"
            + "|(?:reading|interpreting|taking|treating|understanding|assuming)\\s+(?:your|the|this|that|it\\b|[\"\u0027\u201c\u2018])"
            + "|(?:assuming|if)\\s+(?:you|your question|the question)\\b"
            + "|by\\s+[\"'\u201c\u2018].{1,60}[\"'\u201d\u2019]\\s+(?:i|we)\\s+(?:understand|assume|take|read|mean)\\b"
            + "|(?:your|the)\\s+question\\s+(?:is|seems|appears|can be|could be)\\s+(?:about|to|asking|read|ambiguous)\\b"
            + ")");

    private static final String SOURCES = "(?:selected |provided |given |retrieved |available |supplied |cited |"
            + "these |those |the )*(?:passages?|sources?|books?|excerpts?|texts?|evidence|library|material|extracts?|"
            + "documents?|results?)";
    private static final Pattern EVIDENCE_LIMIT = Pattern.compile("(?i)^(?:"
            + "(?:the|these|those|all|both|each|none of the|neither of the|no)\\s+" + SOURCES + "\\s+(?:\\w+\\s+){0,3}?"
            + "(?:do(?:es)?\\s+not|don'?t|doesn'?t|did\\s+not|didn'?t|never|cannot|can'?t|fail\\s+to|stop\\s+short|"
            + "only\\s+(?:say|state|cover|mention|address|discuss|establish|contain|show)|"
            + "(?:say|state|cover|mention|address|discuss|establish|contain|show|settle|answer)\\s+(?:nothing|little|no)\\b)"
            + "|(?:none|neither)\\s+of\\s+(?:the|these|those)\\s+" + SOURCES
            + "|nothing\\s+in\\s+(?:the|these|those)\\s+" + SOURCES
            + "|(?:there\\s+(?:is|are|was|were)|there'?s)\\s+(?:no|nothing|little|not\\s+enough)\\s+"
            + "(?:\\w+\\s+){0,3}?(?:in|within|among|from)\\s+(?:the|these|those)\\s+" + SOURCES
            + "|(?:there\\s+(?:is|are|was|were)|there'?s)\\s+no\\s+(?:\\w+\\s+){0,2}?"
            + "(?:mention|discussion|information|evidence|explanation|statement|passage|answer)\\b"
            + "|(?:i|we)\\s+(?:could\\s+not|couldn'?t|can(?:not|'t)|did\\s+not|didn'?t|found|find|have\\s+found)\\s+"
            + "(?:\\w+\\s+){0,10}?(?:in|within|among)\\s+(?:the|these|those)\\s+" + SOURCES
            + "|(?:unfortunately|however|that\\s+said|note\\s+that|to\\s+be\\s+clear|so)\\s*,?\\s+"
            + "(?:the|these|those|none of the)\\s+" + SOURCES + "\\s+(?:\\w+\\s+){0,3}?"
            + "(?:do(?:es)?\\s+not|don'?t|doesn'?t|did\\s+not|didn'?t|never|cannot|can'?t|fail\\s+to)"
            + ")\\b");

    private static final Pattern LETTER_WORD = Pattern.compile("\\p{L}[\\p{L}\\p{N}'\u2019-]*");

    private NonClaims() {
    }

    /**
     * Whether a sentence of an answer without a citation is certainly not a claim about the subject matter.
     *
     * @param claim the sentence as the answer wrote it (Markdown included), without markers and tags
     */
    static boolean isNonClaim(String claim) {
        if (claim == null) {
            return true;
        }
        String raw = claim.strip().replace('\u2019', '\'').replace('\u2018', '\'');
        if (raw.isEmpty()) {
            return true;
        }
        boolean heading = raw.startsWith("#");
        String text = EMPHASIS.matcher(MARKDOWN_PREFIX.matcher(raw).replaceFirst("")).replaceAll("").strip();
        if (text.isEmpty() || !Sentences.hasLetters(text)) {
            return true;
        }
        if (heading || text.endsWith("?") || text.endsWith(":") || text.endsWith("\uFF1A")) {
            return true;
        }
        int words = words(text);
        boolean closed = text.endsWith(".") || text.endsWith("!") || text.endsWith("\u2026");
        if (!closed && (isEmphasisOnly(raw) || (words <= 6 && titleCase(text)))) {
            return true;
        }
        String opening = text.length() > 12 ? text.substring(12) : "";
        if (CONTINUES.matcher(opening).find()) {
            return false;
        }
        return INTERPRETATION.matcher(text).find() || EVIDENCE_LIMIT.matcher(text).find();
    }

    private static boolean isEmphasisOnly(String raw) {
        String stripped = MARKDOWN_PREFIX.matcher(raw).replaceFirst("");
        return (stripped.startsWith("**") && stripped.endsWith("**") && stripped.length() > 4)
                || (stripped.startsWith("__") && stripped.endsWith("__") && stripped.length() > 4);
    }

    private static int words(String text) {
        var m = LETTER_WORD.matcher(text);
        int n = 0;
        while (m.find()) {
            n++;
        }
        return n;
    }

    /** Every word of four letters or more starts with a capital: a title rather than a sentence. */
    private static boolean titleCase(String text) {
        var m = LETTER_WORD.matcher(text);
        int long_ = 0;
        while (m.find()) {
            String word = m.group();
            if (word.length() >= 4) {
                long_++;
                if (!Character.isUpperCase(word.codePointAt(0))) {
                    return false;
                }
            }
        }
        return long_ > 0;
    }
}
