package retrievaleval;

import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * What every phase used: the calls that were made now (paid this run), the results taken from the cache and the tokens
 * and USD of both. The USD of a cached result is what it cost when it was made, so a re-run still reports the cost of
 * an index.
 */
final class Ledger {

    static final class Phase {
        final AtomicLong calls = new AtomicLong();
        final AtomicLong cached = new AtomicLong();
        final AtomicLong inputTokens = new AtomicLong();
        final AtomicLong outputTokens = new AtomicLong();
        /** Tokens of the calls this run paid for (cache hits excluded). */
        final AtomicLong paidInputTokens = new AtomicLong();
        final AtomicLong paidOutputTokens = new AtomicLong();
        final AtomicLong micros = new AtomicLong();
        final AtomicLong paidMicros = new AtomicLong();

        double usdTotal() {
            return micros.get() / 1e6;
        }

        double usdPaidNow() {
            return paidMicros.get() / 1e6;
        }

        long total() {
            return calls.get() + cached.get();
        }
    }

    private final Map<String, Phase> phases = new ConcurrentHashMap<>();

    void record(String phase, boolean fromCache, long inTokens, long outTokens, double usd) {
        Phase p = phases.computeIfAbsent(phase, k -> new Phase());
        (fromCache ? p.cached : p.calls).incrementAndGet();
        p.inputTokens.addAndGet(inTokens);
        p.outputTokens.addAndGet(outTokens);
        long micro = Math.round(usd * 1e6);
        p.micros.addAndGet(micro);
        if (!fromCache) {
            p.paidMicros.addAndGet(micro);
            p.paidInputTokens.addAndGet(inTokens);
            p.paidOutputTokens.addAndGet(outTokens);
        }
    }

    /** Corrects a phase to what the call log measured: tokens and USD of calls this run paid for (may be negative). */
    void adjust(String phase, long inTokens, long outTokens, double usd) {
        Phase p = phases.computeIfAbsent(phase, k -> new Phase());
        p.inputTokens.addAndGet(inTokens);
        p.outputTokens.addAndGet(outTokens);
        p.paidInputTokens.addAndGet(inTokens);
        p.paidOutputTokens.addAndGet(outTokens);
        long micro = Math.round(usd * 1e6);
        p.micros.addAndGet(micro);
        p.paidMicros.addAndGet(micro);
    }

    Phase phase(String name) {
        return phases.computeIfAbsent(name, k -> new Phase());
    }

    /** Phases by name. */
    Map<String, Phase> snapshot() {
        return new TreeMap<>(phases);
    }

    /** Calls made to a vendor in this run (cache hits are not calls). */
    long vendorCalls() {
        return phases.values().stream().mapToLong(p -> p.calls.get()).sum();
    }

    double paidNow() {
        return phases.values().stream().mapToDouble(Phase::usdPaidNow).sum();
    }
}
