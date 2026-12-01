package retrievaleval;

import java.sql.Timestamp;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Compares what the evaluation's own accounting recorded with what the application's call log ({@code llm_call}) holds for
 * the calls this run made. The accounting sees a call only when it succeeds and reports its usage; the log also holds the
 * calls that failed after the vendor had billed them and the retries, and the production retriever's own calls (its query
 * embedding and its relevance decisions). The difference is charged to the ledger and the spend cap, so those costs
 * count. For the retriever's decisions the log's usage replaces the estimate (in both directions).
 */
final class UsageAudit {

    /** The purposes of the production retriever's own calls: their phase is the one that called the retriever. */
    static final String RETRIEVER_PHASE = "filter.production";
    private static final Set<String> RETRIEVER_PURPOSES = Set.of("SEARCH_QUERY", "SEARCH_RELEVANCE");
    private static final Set<String> ESTIMATED_PHASES = Set.of(RETRIEVER_PHASE);

    /** What the log holds for one phase. */
    record Measured(String phase, long calls, long inputTokens, long outputTokens, double usd) {
    }

    private final JdbcClient jdbc;
    private final EvalConfig config;
    private final Ledger ledger;
    private final Budget budget;
    private final Set<String> unpriced = new LinkedHashSet<>();
    private Timestamp since;

    UsageAudit(JdbcClient jdbc, EvalConfig config, Ledger ledger, Budget budget) {
        this.jdbc = jdbc;
        this.config = config;
        this.ledger = ledger;
        this.budget = budget;
    }

    /**
     * Starts the window: only calls that started from now on belong to this run. The log stamps a call with the clock of the
     * application, so the window is taken from the same clock (the database's own clock may differ, as it does in a container).
     */
    void begin() {
        since = Timestamp.from(java.time.Instant.now());
    }

    /** Models of the log that have no price in the table (the fallback price was used). */
    Set<String> unpriced() {
        return unpriced;
    }

    /** The log's calls of this run by phase. */
    Map<String, Measured> measure() {
        Map<String, long[]> sums = new LinkedHashMap<>();
        Map<String, Double> usd = new LinkedHashMap<>();
        jdbc.sql("""
                SELECT purpose, model, count(*) AS calls, coalesce(sum(input_tokens), 0) AS input,
                       coalesce(sum(output_tokens), 0) AS output
                FROM llm_call
                WHERE started_at >= :since AND (purpose LIKE 'eval.%' OR purpose IN ('SEARCH_QUERY', 'SEARCH_RELEVANCE'))
                GROUP BY purpose, model""")
                .param("since", since)
                .query((rs, n) -> {
                    String phase = phaseOf(rs.getString("purpose"));
                    String model = rs.getString("model");
                    long in = rs.getLong("input");
                    long out = rs.getLong("output");
                    if (!config.priced(model)) {
                        unpriced.add(model);
                    }
                    EvalConfig.Price price = config.price(model);
                    long[] sum = sums.computeIfAbsent(phase, k -> new long[3]);
                    sum[0] += rs.getLong("calls");
                    sum[1] += in;
                    sum[2] += out;
                    usd.merge(phase, (in * price.input + out * price.output) / 1e6, Double::sum);
                    return 0;
                }).list();
        Map<String, Measured> result = new LinkedHashMap<>();
        sums.forEach((phase, s) -> result.put(phase, new Measured(phase, s[0], s[1], s[2], usd.get(phase))));
        return result;
    }

    static String phaseOf(String purpose) {
        return RETRIEVER_PURPOSES.contains(purpose) ? RETRIEVER_PHASE : purpose.substring("eval.".length());
    }

    /**
     * Brings the ledger and the cap to the log. A phase whose own accounting uses an estimate (the retriever's decisions)
     * is set to the measurement when the log has usage; any other phase is only raised (never below what the vendor
     * reported through the gateway).
     *
     * @return what was measured, for the phases that were adjusted
     * @throws SpendCapReached when the corrected spend is past the cap
     */
    Map<String, Measured> reconcile() {
        Map<String, Measured> adjusted = new LinkedHashMap<>();
        for (Measured m : measure().values()) {
            Ledger.Phase paid = ledger.phase(m.phase());
            double delta = m.usd() - paid.usdPaidNow();
            boolean estimated = ESTIMATED_PHASES.contains(m.phase());
            // the ledger rounds each call to a micro-dollar: a difference of that size is rounding, not an unseen call
            double rounding = 2e-6 + 0.002 * m.usd();
            if (estimated ? (m.inputTokens() + m.outputTokens() == 0 || Math.abs(delta) < rounding) : delta <= rounding) {
                continue;
            }
            ledger.adjust(m.phase(), estimated ? m.inputTokens() - paid.paidInputTokens.get() : 0,
                    estimated ? m.outputTokens() - paid.paidOutputTokens.get() : 0, delta);
            budget.charge(delta);
            adjusted.put(m.phase(), m);
        }
        budget.checkCap();
        return adjusted;
    }
}
