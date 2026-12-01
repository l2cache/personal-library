package com.personallibrary.processing;

/**
 * How a stage ended: {@code DONE} with an optional one-line summary, or {@code SKIPPED} with the reason.
 *
 * <p>A {@code DONE} outcome can be <i>degraded</i>: the stage produced a usable fallback result because a vendor call
 * failed (not because the model answered something unusable; that is a final result). The engine runs a degraded
 * stage again with its normal backoff and attempt budget; when the budget is spent the job stays {@code DONE} with
 * the {@code degradedReason}, and the retry endpoint runs it again.
 */
public record StageOutcome(Kind kind, String summary, String degradedReason, boolean supplementary) {

    public enum Kind { DONE, SKIPPED }

    public StageOutcome(Kind kind, String summary, String degradedReason) {
        this(kind, summary, degradedReason, false);
    }

    public StageOutcome(Kind kind, String summary) {
        this(kind, summary, null, false);
    }

    public static StageOutcome done(String summary) {
        return new StageOutcome(Kind.DONE, summary, null, false);
    }

    /**
     * Done, and what the stage stored changes nothing the stages behind it read (embeddings made for a space that is
     * only being filled): the engine does not queue them again.
     */
    public static StageOutcome supplementary(String summary) {
        return new StageOutcome(Kind.DONE, summary, null, true);
    }

    /** Done with a fallback result because of {@code reason} (a vendor call failed); see the class comment. */
    public static StageOutcome degraded(String summary, String reason) {
        return new StageOutcome(Kind.DONE, summary, reason);
    }

    public static StageOutcome skipped(String reason) {
        return new StageOutcome(Kind.SKIPPED, reason, null);
    }
}
