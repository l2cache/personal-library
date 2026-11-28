package com.personallibrary.model.internal;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.springframework.ai.decision.DecisionModel;
import org.springframework.ai.decision.DecisionOptions;
import org.springframework.ai.decision.DecisionPrompt;
import org.springframework.ai.decision.DecisionResponse;

import com.personallibrary.model.DecisionPriority;
import com.personallibrary.model.DecisionProperties;
import com.personallibrary.model.StubDecider;

/** The offline decision vendor: {@link StubDecisionModel} plus the scripted {@link StubDecider} beans. */
final class StubDecisionVendor extends SpringAiDecisionVendor {

    static final String KEY = "stub";

    /** Small enough that a test can provoke splitting without building a huge state. */
    private static final Limits LIMITS = new Limits(400, 64_000, 32_000);

    private final StubDecisionModel model = new StubDecisionModel();
    private final Map<String, StubDecider> deciders = new HashMap<>();

    StubDecisionVendor(List<StubDecider> beans, DecisionProperties properties) {
        super(4, properties);
        for (StubDecider decider : beans) {
            if (deciders.put(decider.decisionId(), decider) != null) {
                throw new IllegalStateException("Two stub deciders for decision " + decider.decisionId());
            }
        }
    }

    @Override
    public String key() {
        return KEY;
    }

    @Override
    public Limits limits() {
        return LIMITS;
    }

    @Override
    protected DecisionModel model(DecisionPriority priority) {
        return model;
    }

    @Override
    protected DecisionOptions options(Request request) {
        return DecisionOptions.builder().model(request.model()).build();
    }

    /** Asks the decider of this decision, if any, for scripted verdicts; the lexical model answers the rest. */
    @Override
    protected DecisionResponse invoke(Request request, DecisionPrompt prompt) {
        Map<String, StubDecider.Verdict> scripted = new HashMap<>();
        StubDecider decider = deciders.get(request.decisionId());
        if (decider != null) {
            List<StubDecider.Question> questions = request.questions().stream().map(q -> new StubDecider.Question(
                    q.key(), q.type().key, q.instructions(), q.optionNames())).toList();
            Map<String, StubDecider.Verdict> byKey = decider
                    .decide(new StubDecider.Request(request.decisionId(), request.state(), questions));
            for (DecisionRenderer.RenderedQuestion q : request.questions()) {
                StubDecider.Verdict verdict = byKey.get(q.key());
                if (verdict != null) {
                    scripted.put(q.vendorName(), verdict);
                }
            }
        }
        return model.call(prompt, scripted);
    }
}
