package com.personallibrary.conversation;

import com.personallibrary.retrieval.ScopeKind;

/**
 * What a question asks for. The intent chooses the prompt file that answers and how the passages are found; the
 * grounding mode and the scope are chosen independently of it.
 *
 * <ul>
 *   <li>{@code ANSWER}: a direct answer from retrieved passages.</li>
 *   <li>{@code EXPLAIN}: the same, in plain language.</li>
 *   <li>{@code SUMMARIZE}: a summary of the chapter, section or book the scope is, from its stored summaries and the
 *       passages they rest on.</li>
 *   <li>{@code TRANSLATE_EXPLAIN}: what the passages say, written in the owner's language (the setting, or the language of
 *       the question), also when the books are in another language.</li>
 *   <li>{@code APPLY}: how the ideas of the books bear on a problem the owner describes.</li>
 *   <li>{@code RESEARCH}: the model searches, reads the outline and reads passages in several rounds before it answers.</li>
 *   <li>{@code COMPARE}: what the authors of several books say about a subject, set side by side (definitions,
 *       assumptions, limitations, positions, disagreements), as a structured {@link Comparison}.</li>
 * </ul>
 */
public enum Intent {
    ANSWER("answers the question directly from the passages that bear on it"),
    EXPLAIN("explains in plain language, for a reader new to the subject, what the books say about the question"),
    SUMMARIZE("summarises the chapter, section or book that is selected: what it covers and establishes"),
    TRANSLATE_EXPLAIN("explains what a passage or term means and writes the explanation in another language than the book's"),
    APPLY("applies the ideas of the books to a problem or situation the reader describes"),
    RESEARCH("investigates a broad or multi-part question: searches, reads the outline and several passages, then answers"),
    COMPARE("compares what several books or authors say about a subject: their definitions, assumptions, limitations, positions and where they disagree");

    private final String routingHint;

    Intent(String routingHint) {
        this.routingHint = routingHint;
    }

    /** Id of the prompt file that answers this intent. */
    public String promptId() {
        return switch (this) {
            case ANSWER -> "answer/answer";
            case EXPLAIN -> "answer/explain";
            case SUMMARIZE -> "answer/summarize";
            case TRANSLATE_EXPLAIN -> "answer/translate-explain";
            case APPLY -> "answer/apply";
            case RESEARCH -> "answer/research";
            case COMPARE -> "answer/compare";
        };
    }

    /** What the routing decision is told this intent is for. */
    public String routingHint() {
        return routingHint;
    }

    /**
     * Whether a scope of this kind can be asked with this intent: a summary needs one book or one section, a comparison
     * several books (whether the books of the scope have at least two different authors is known only when the scope is
     * resolved: {@code IntentRouter#options} and the check of {@code AnswerService} decide that).
     */
    public boolean fits(ScopeKind scope) {
        boolean oneBookOrSection = scope == ScopeKind.BOOK || scope == ScopeKind.SECTION;
        return switch (this) {
            case SUMMARIZE -> oneBookOrSection;
            case COMPARE -> !oneBookOrSection;
            default -> true;
        };
    }

    /** Whether the intent finds its passages by a search for the question (the others read or choose them themselves). */
    public boolean searches() {
        return this != SUMMARIZE && this != RESEARCH && this != COMPARE;
    }
}
