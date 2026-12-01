package com.personallibrary.discovery.internal;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.personallibrary.conversation.GroundedEvidence;
import com.personallibrary.discovery.DiscoveryRun.DiscoveryNote;
import com.personallibrary.model.CallContext;
import com.personallibrary.model.GenerationGateway;
import com.personallibrary.model.GenerationResult;
import com.personallibrary.model.ModelException;
import com.personallibrary.model.ModelOverride;
import com.personallibrary.model.PromptCall;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The generation call of a discovery synthesis and the claim check of what it wrote: two tries for a structured answer
 * the schema accepts (the second asks for a shorter one), and the checks every statement goes through. A call that fails
 * for the vendor's reasons is a result with the reason in it, never an empty success; a wrong prompt file is a bug and is
 * thrown.
 */
@Component
class Synthesis {

    private static final Logger log = LoggerFactory.getLogger(Synthesis.class);

    /** What the model returned: the JSON of the answer, or why there is none. */
    record Generated(JsonNode json, String problem) {
        boolean ok() {
            return json != null;
        }
    }

    /** How a statement fared in the claim check. */
    enum Support { SUPPORTED, UNSUPPORTED, UNCHECKED, NONE }

    private final GenerationGateway generation;
    private final GroundedEvidence grounding;
    private final JsonMapper json;

    Synthesis(GenerationGateway generation, GroundedEvidence grounding, JsonMapper json) {
        this.generation = generation;
        this.grounding = grounding;
        this.json = json;
    }

    Generated generate(String promptId, Map<String, Object> variables, ModelOverride override, CallContext context) {
        String problem = null;
        for (int attempt = 0; attempt < 2; attempt++) {
            Map<String, Object> vars = new LinkedHashMap<>(variables);
            vars.put("retry", attempt > 0);
            GenerationResult result;
            try {
                result = generation.complete(new PromptCall(promptId, vars, override, context));
            } catch (ModelException e) {
                if (e.code() != null && e.code().startsWith("PROMPT_")) {
                    throw e;
                }
                if ("MODEL_OUTPUT_INVALID".equals(e.code())) {
                    problem = e.truncated() ? "the answer was cut off at the output limit"
                            : "the answer did not satisfy the schema: " + e.getMessage();
                    log.warn("The synthesis of {} was not usable (attempt {}): {}", promptId, attempt + 1, e.getMessage());
                    continue;
                }
                return new Generated(null, e.code() + ": " + e.getMessage());
            }
            try {
                return new Generated(json.readTree(result.structuredJson()), null);
            } catch (RuntimeException e) {
                problem = "the answer was not JSON";
            }
        }
        return new Generated(null, problem);
    }

    /** What the claim check made of each statement, by the ids the statements were given. */
    record Checked(Map<String, Support> support, DiscoveryNote note, boolean ran) {
    }

    Checked check(List<GroundedEvidence.Claim> claims, List<GroundedEvidence.Passage> passages, CallContext context) {
        Map<String, Support> support = new LinkedHashMap<>();
        if (claims.isEmpty()) {
            return new Checked(support, null, true);
        }
        GroundedEvidence.Verdicts verdicts = grounding.check(claims, passages, context);
        if (!verdicts.ran()) {
            claims.forEach(c -> support.put(c.id(), Support.UNCHECKED));
            return new Checked(support, new DiscoveryNote("CLAIM_CHECK_UNAVAILABLE", "The statements could not be checked"
                    + " against their passages (" + verdicts.reason() + "); they are shown unchecked."), false);
        }
        for (GroundedEvidence.Claim c : claims) {
            support.put(c.id(), verdicts.unsupported().contains(c.id()) ? Support.UNSUPPORTED
                    : verdicts.unchecked().contains(c.id()) ? Support.UNCHECKED : Support.SUPPORTED);
        }
        return new Checked(support, verdicts.unchecked().isEmpty() ? null : new DiscoveryNote("CLAIMS_UNCHECKED",
                verdicts.unchecked().size() + " statements had no usable verdict from the check and are shown unchecked."),
                true);
    }
}
