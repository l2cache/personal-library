package com.personallibrary.conversation;

/** What a question asks for. {@code ANSWER}: a direct answer. {@code EXPLAIN}: the same, in plain language. */
public enum Intent {
    ANSWER, EXPLAIN;

    /** Id of the prompt file that answers this intent. */
    public String promptId() {
        return switch (this) {
            case ANSWER -> "answer/answer";
            case EXPLAIN -> "answer/explain";
        };
    }
}
