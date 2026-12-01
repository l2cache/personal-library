package retrievaleval;

import java.util.List;

/**
 * Model outputs that failed (a judgment with no usable grade, a passage without a context, a passage without generated
 * questions). A failure is never a silent grade or an empty text: above {@link EvalConfig#degradedShare} of its kind the run
 * is reported as degraded, above {@link EvalConfig#abortShare} it stops.
 */
final class Failures {

    enum Level { OK, DEGRADED, ABORT }

    /** @param what "judgments", "contexts" or "doc2query outputs" */
    record Count(String what, long failed, long total) {
        double share() {
            return total == 0 ? 0 : failed / (double) total;
        }
    }

    /** Thrown when a kind of output failed above the abort share: the run stops, the cache keeps what was paid for. */
    static final class RunAborted extends RuntimeException {
        private final transient List<Count> counts;

        RunAborted(String message, List<Count> counts) {
            super(message);
            this.counts = counts;
        }

        List<Count> counts() {
            return counts;
        }
    }

    private Failures() {
    }

    static Level level(Count count, EvalConfig config) {
        double share = count.share();
        if (share > config.abortShare) {
            return Level.ABORT;
        }
        return share > config.degradedShare ? Level.DEGRADED : Level.OK;
    }

    /** The worst level over the counts. */
    static Level worst(List<Count> counts, EvalConfig config) {
        Level worst = Level.OK;
        for (Count c : counts) {
            Level level = level(c, config);
            if (level.compareTo(worst) > 0) {
                worst = level;
            }
        }
        return worst;
    }

    /** Stops the run when a count is above the abort share. */
    static void abortIfNeeded(List<Count> counts, EvalConfig config) {
        for (Count c : counts) {
            if (level(c, config) == Level.ABORT) {
                throw new RunAborted(c.failed() + " of " + c.total() + " " + c.what() + " failed ("
                        + String.format(java.util.Locale.ROOT, "%.1f%%", c.share() * 100) + ", more than "
                        + String.format(java.util.Locale.ROOT, "%.0f%%", config.abortShare * 100)
                        + "): the run is aborted; what was paid for is in the cache", counts);
            }
        }
    }

    /** The status of a finished run: failures above the degraded share outrank a shortfall in the test set. */
    static String statusOf(boolean belowMinimum, boolean belowTarget, boolean degraded) {
        if (degraded) {
            return "COMPLETE_DEGRADED";
        }
        if (belowMinimum) {
            return "COMPLETE_WITH_SHORTFALL";
        }
        return belowTarget ? "COMPLETE_BELOW_TARGET" : "COMPLETE";
    }
}
