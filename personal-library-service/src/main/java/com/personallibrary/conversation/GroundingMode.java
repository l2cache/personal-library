package com.personallibrary.conversation;

/**
 * How far an answer may go beyond the books, independent of which books are consulted (the scope).
 *
 * <ul>
 *   <li>{@link #STRICT_LIBRARY}: every substantive claim is supported by a passage; when the sources do not answer, the
 *       answer says what they do establish and where the evidence ends. Claims are checked after the answer is written.</li>
 *   <li>{@link #LIBRARY_FIRST}: the books lead; whatever comes from general knowledge is marked as such.</li>
 *   <li>{@link #GENERAL}: general knowledge leads; what is said about the books is attributed to passages.</li>
 * </ul>
 */
public enum GroundingMode {
    STRICT_LIBRARY, LIBRARY_FIRST, GENERAL;

    /** Id of the prompt file whose text is the grounding block of the answer prompt. */
    public String promptId() {
        return switch (this) {
            case STRICT_LIBRARY -> "answer/grounding-strict";
            case LIBRARY_FIRST -> "answer/grounding-library-first";
            case GENERAL -> "answer/grounding-general";
        };
    }

    /** Whether the answer may contain {@code <gk>} spans of general knowledge. */
    public boolean allowsGeneralKnowledge() {
        return this != STRICT_LIBRARY;
    }
}
