package retrievaleval;

import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

import com.personallibrary.model.CallContext;
import com.personallibrary.model.GenerationGateway;
import com.personallibrary.model.GenerationResult;
import com.personallibrary.model.ModelOverride;
import com.personallibrary.model.PromptCall;

/**
 * Generation calls of the evaluation: every call goes through the application's {@link GenerationGateway} (vendor
 * adapters, retries, structured output, call log), is cached by the hash of its prompt file and inputs, is counted in
 * the {@link Ledger} and reserved against the spend cap before it is made.
 */
class Llm {

    /** @param text the model's answer (JSON when the prompt has a schema) */
    record Result(String text, boolean cached, long inputTokens, long outputTokens, double usd, String model) {
    }

    private final GenerationGateway gateway;
    private final PromptFiles prompts;
    private final FileCache cache;
    private final Ledger ledger;
    private final Budget budget;
    private final EvalConfig config;
    private final boolean stubProfile;

    Llm(GenerationGateway gateway, PromptFiles prompts, FileCache cache, Ledger ledger, Budget budget, EvalConfig config,
            boolean stubProfile) {
        this.gateway = gateway;
        this.prompts = prompts;
        this.cache = cache;
        this.ledger = ledger;
        this.budget = budget;
        this.config = config;
        this.stubProfile = stubProfile;
    }

    /**
     * @param phase        the ledger and cache phase ("questions", "validate", "judge", "v2.context", ...)
     * @param maxOutTokens the most the answer may have (for the worst-case reservation)
     * @throws SpendCapReached before the call when it could take the spend over the cap
     */
    Result call(String phase, String promptId, Map<String, Object> variables, String vendor, String model, int maxOutTokens) {
        Map<String, Object> vars = withBoundary(variables);
        String key = key(prompts, promptId, variables, vendor, model);
        Optional<FileCache.Entry> hit = cache.get(phase, key);
        if (hit.isPresent()) {
            FileCache.Entry e = hit.get();
            ledger.record(phase, true, e.inputTokens(), e.outputTokens(), e.usd());
            return new Result(e.output(), true, e.inputTokens(), e.outputTokens(), e.usd(), e.model());
        }
        long estIn = Tokens.estimate(prompts.text(promptId)) + Tokens.estimate(Json.canonical(vars)) + 50;
        double worst = usd(model, estIn, maxOutTokens);
        budget.reserve(worst);
        long started = System.nanoTime();
        GenerationResult result;
        try {
            result = gateway.complete(PromptCall.of(promptId, vars, CallContext.of("eval." + phase))
                    .withOverrides(ModelOverride.model(vendor, model)));
        } catch (RuntimeException e) {
            budget.release(worst);
            throw e;
        }
        long ms = (System.nanoTime() - started) / 1_000_000;
        if (!stubProfile && result.model() != null && !vendor.equals(result.model().vendor())) {
            budget.release(worst);
            throw new IllegalStateException("The call to " + vendor + "/" + model + " was answered by "
                    + result.model().vendor() + "/" + result.model().model() + " (" + result.model().substitutionReason()
                    + "). The evaluation needs the model families to stay apart; set the missing API key.");
        }
        long in = result.usage() != null && result.usage().input() != null ? result.usage().input() : estIn;
        long out = result.usage() != null && result.usage().output() != null ? result.usage().output()
                : Tokens.estimate(result.text());
        double usd = usd(model, in, out);
        budget.settle(worst, usd);
        String text = result.structuredJson() != null ? result.structuredJson() : result.text();
        cache.put(phase, key, new FileCache.Entry(text, in, out, usd, vendor + "/" + model, ms));
        ledger.record(phase, false, in, out, usd);
        return new Result(text, false, in, out, usd, vendor + "/" + model);
    }

    private static Map<String, Object> withBoundary(Map<String, Object> variables) {
        Map<String, Object> vars = new HashMap<>(variables);
        vars.put("boundary", "b" + Json.hashOf(variables).substring(0, 12));
        return vars;
    }

    /** The cache key of a call: what a run would look up. The dry run uses it to count only results that still match. */
    static String key(PromptFiles prompts, String promptId, Map<String, Object> variables, String vendor, String model) {
        return Json.hashOf(promptId, prompts.sha(promptId), vendor, model, withBoundary(variables));
    }

    double usd(String model, long inputTokens, long outputTokens) {
        EvalConfig.Price p = config.price(model);
        return (inputTokens * p.input + outputTokens * p.output) / 1e6;
    }

    /** A prompt file that is itself wrong is a defect of the harness, not a failed call: it stops the run. */
    static void failIfPromptDefect(com.personallibrary.model.ModelException e) {
        String message = String.valueOf(e.getMessage());
        if (message.startsWith("Prompt ") && message.contains(" is invalid")) {
            throw e;
        }
    }
}
