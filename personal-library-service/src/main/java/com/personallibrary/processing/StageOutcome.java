package com.personallibrary.processing;

/** How a stage ended: {@code DONE} with an optional one-line summary, or {@code SKIPPED} with the reason. */
public record StageOutcome(Kind kind, String summary) {

    public enum Kind { DONE, SKIPPED }

    public static StageOutcome done(String summary) {
        return new StageOutcome(Kind.DONE, summary);
    }

    public static StageOutcome skipped(String reason) {
        return new StageOutcome(Kind.SKIPPED, reason);
    }
}
