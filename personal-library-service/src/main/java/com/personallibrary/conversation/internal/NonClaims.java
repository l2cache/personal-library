package com.personallibrary.conversation.internal;

import java.util.regex.Pattern;

/**
 * A deterministic pre-filter of the strict-mode claim check: sentences that are certainly not a claim about the subject
 * matter are not put to the {@code substantive} question, so that they are never flagged as uncited and do not trigger the
 * paid repair pass. It is deliberately narrow: <b>when unsure, the sentence goes to the model.</b>
 *
 * <p>Only a sentence without a citation can be skipped (a cited sentence is always checked for support), and only one of
 * these shapes:
 *
 * <ul>
 *   <li>a Markdown heading ({@code #}) of at most ten words, without a full stop or digits;</li>
 *   <li>a line that is only bold, opens with a heading word ("What", "How", "Summary", "Overview", ...), has no full stop,
 *       colon or digit and at most ten words ("**What the passages say about DSLs**");</li>
 *   <li>a short lead-in that opens with "Here", "Below", "The following", ... and ends with a colon (at most six words, no
 *       comma, no digit);</li>
 *   <li>a question to the reader ("Which of the two do you mean?": it addresses "you" or "your");</li>
 *   <li>a remark on how the question was read, only when it names the question or quotes the words it is about ("I'm
 *       reading 'the second one' as ...", "I take the question to mean ...");</li>
 *   <li>a statement about the limits of the evidence, only with an unambiguous subject (the passages, the sources, the
 *       excerpts, the selected books, the provided texts, or "none of" them), a negation and an evidence verb ("do not
 *       say", "never mention", "do not cover"), and <em>nothing asserted after it</em>: a comma, a semicolon, a colon, a
 *       parenthesis, a dash, "and", "but", "which", "because" ... anywhere sends the sentence to the model.</li>
 * </ul>
 *
 * A bare "If you ...", "Reading the ...", "Understanding ...", "I assume ...", a Title Case line, a question that is not
 * addressed to the reader and an ordinary negation about the subject ("The library does not support transactions.") are
 * never skipped here.
 */
final class NonClaims {

    private static final Pattern MARKDOWN_PREFIX = Pattern.compile("^(?:>\\s*|[-*+\u2022]\\s+|\\d{1,3}[.)]\\s+)+");
    private static final Pattern EMPHASIS = Pattern.compile("[*_`]+");
    private static final Pattern DIGIT = Pattern.compile("\\d");
    private static final Pattern WORD = Pattern.compile("\\p{L}[\\p{L}\\p{N}'-]*");

    private static final Pattern HEADING_WORD = Pattern.compile("(?i)^(?:what|how|why|when|where|which|who|overview|"
            + "summary|conclusion|introduction|background|definitions?|key points|main points|short answer|"
            + "direct answer|answer|sources|limitations|comparison|examples?|details|context|evidence|takeaways?|"
            + "recommendations?)\\b");
    private static final Pattern LEAD_IN = Pattern.compile("(?i)^(?:here|below|the following|these|those|this|in short|"
            + "in summary|summary|overview|what the (?:books|passages|sources|excerpts) say|key points|main points)\\b");

    private static final Pattern INTERPRETATION = Pattern.compile("(?i)^(?:"
            + "(?:i'm|i am|i|we're|we are|we)\\s+(?:reading|read|interpreting|interpret|taking|take|understanding|"
            + "understand)\\s+[\"\u201c'\u2018][^\"\u201d\u2019]{1,80}[\"\u201d'\u2019]\\s+(?:as|to mean)\\b"
            + "|(?:i'm|i am|i|we're|we are|we)\\s+(?:reading|read|interpreting|interpret|taking|take|understanding|"
            + "understand)\\s+(?:your|the|this|that)\\s+(?:question|request|query)\\s+(?:as|to mean|to be|to ask)\\b)");

    private static final String SUBJECT = "(?:(?:the|these|those|all|both)\\s+)?(?:(?:selected|provided|given|retrieved|"
            + "available|supplied|cited)\\s+)*(?:passages|sources|excerpts|books|texts)";
    private static final String NEGATION = "(?:do(?:es)?\\s+not|don't|doesn't|did\\s+not|didn't|never|cannot|can't|"
            + "fail\\s+to)";
    private static final String EVIDENCE_VERB = "(?:say|state|mention|address|discuss|cover|contain|establish|settle|"
            + "answer|specify|explain|show|give|provide|include|define|describe)";
    private static final Pattern EVIDENCE_LIMIT = Pattern.compile("(?i)^(?:"
            + "(?:" + SUBJECT + ")\\s+" + NEGATION + "\\s+" + EVIDENCE_VERB + "\\b[^,;:()\u2013\u2014]*"
            + "|none\\s+of\\s+(?:the|these|those)\\s+(?:(?:selected|provided|given|retrieved|available)\\s+)*"
            + "(?:passages|sources|excerpts|books|texts)\\s+" + EVIDENCE_VERB + "(?:e?s)?\\b[^,;:()\u2013\u2014]*"
            + "|nothing\\s+in\\s+(?:the|these|those)\\s+(?:(?:selected|provided|given|retrieved|available)\\s+)*"
            + "(?:passages|sources|excerpts|books|texts)\\s+" + EVIDENCE_VERB + "(?:e?s)?\\b[^,;:()\u2013\u2014]*"
            + "|there\\s+is\\s+no\\s+(?:mention|discussion|information|evidence)\\s+(?:of|about|on)\\s+"
            + "[^,;:()\u2013\u2014]*?\\s+in\\s+(?:the|these|those)\\s+(?:(?:selected|provided|given|retrieved|available)"
            + "\\s+)*(?:passages|sources|excerpts|books|texts)"
            + ")[.!]?$");
    /** Words after which something may be asserted: the sentence goes to the model. */
    private static final Pattern CONTINUES = Pattern.compile("(?i)\\b(?:and|but|or|which|because|since|however|although|"
            + "while|whereas|yet|so|that)\\b|\\s-\\s");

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
        String text = EMPHASIS.matcher(MARKDOWN_PREFIX.matcher(heading ? raw.replaceFirst("^#{1,6}\\s+", "") : raw)
                .replaceFirst("")).replaceAll("").strip();
        if (text.isEmpty() || !Sentences.hasLetters(text)) {
            return true;
        }
        int words = count(text);
        boolean closed = text.endsWith(".") || text.endsWith("!") || text.endsWith("\u2026");
        if (heading) {
            return words <= 10 && !closed && !DIGIT.matcher(text).find();
        }
        if (isBoldOnly(raw)) {
            return words <= 10 && !closed && HEADING_WORD.matcher(text).find() && !DIGIT.matcher(text).find()
                    && text.indexOf(':') < 0;
        }
        if (text.endsWith(":")) {
            String lead = text.substring(0, text.length() - 1);
            return words <= 6 && LEAD_IN.matcher(lead).find() && lead.indexOf(',') < 0 && lead.indexOf(':') < 0
                    && !DIGIT.matcher(lead).find();
        }
        if (text.endsWith("?")) {
            return words <= 15 && Pattern.compile("(?i)\\byou(?:r)?\\b").matcher(text).find();
        }
        if (INTERPRETATION.matcher(text).find()) {
            return true;
        }
        return EVIDENCE_LIMIT.matcher(text).find() && !CONTINUES.matcher(text.replaceFirst(
                "(?i)^.*?\\b(?:say|state|mention|address|discuss|cover|contain|establish|settle|answer|specify|explain|"
                        + "show|give|provide|include|define|describe)s?\\b", "")).find();
    }

    private static boolean isBoldOnly(String raw) {
        String stripped = MARKDOWN_PREFIX.matcher(raw).replaceFirst("");
        return (stripped.startsWith("**") && stripped.endsWith("**") && stripped.length() > 4)
                || (stripped.startsWith("__") && stripped.endsWith("__") && stripped.length() > 4);
    }

    private static int count(String text) {
        var m = WORD.matcher(text);
        int n = 0;
        while (m.find()) {
            n++;
        }
        return n;
    }
}
