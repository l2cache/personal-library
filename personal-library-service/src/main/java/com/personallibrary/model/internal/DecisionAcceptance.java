package com.personallibrary.model.internal;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.http.HttpStatus;

import com.personallibrary.model.DecisionAnswer;
import com.personallibrary.model.ModelException;

/** Applies the thresholds of a decision file to a vendor's raw answer. */
final class DecisionAcceptance {

    private DecisionAcceptance() {
    }

    /** @param vendor the vendor whose calibration the answer comes from, selects {@code accept-at-by-vendor} */
    static DecisionAnswer apply(DecisionRenderer.RenderedQuestion q, DecisionVendor.Raw raw, String vendor) {
        double threshold = q.spec().acceptAtFor(vendor);
        return switch (raw) {
            case DecisionVendor.RawRefusal r -> new DecisionAnswer.Refused(r.reason());
            case DecisionVendor.RawYesNo y -> {
                require(q, DecisionSpec.Type.YES_NO);
                yield new DecisionAnswer.YesNo(y.probability(), y.probability() >= threshold);
            }
            case DecisionVendor.RawChoice c -> {
                require(q, DecisionSpec.Type.CHOICE);
                if (!q.options().containsKey(c.value())) {
                    throw new ModelException(HttpStatus.BAD_GATEWAY, "MODEL_OUTPUT_INVALID",
                            "Question " + q.key() + " was answered with '" + c.value() + "', which is not an option");
                }
                Map<String, Double> probabilities = new LinkedHashMap<>();
                q.options().keySet().forEach(o -> probabilities.put(o, c.probabilities().getOrDefault(o, 0.0)));
                double confidence = c.confidence() != null ? c.confidence()
                        : probabilities.values().stream().mapToDouble(Double::doubleValue).max().orElse(0);
                boolean abstained = c.value().equals(q.spec().abstain());
                yield new DecisionAnswer.Choice(c.value(), confidence, probabilities,
                        confidence >= threshold && !abstained, abstained);
            }
            case DecisionVendor.RawScore s -> {
                require(q, DecisionSpec.Type.SCORE);
                int levels = q.levels().size();
                if (s.nearestLevel() < 0 || s.nearestLevel() >= levels) {
                    throw new ModelException(HttpStatus.BAD_GATEWAY, "MODEL_OUTPUT_INVALID",
                            "Question " + q.key() + " was answered with level " + s.nearestLevel() + " of " + levels);
                }
                List<Double> probabilities = new ArrayList<>(s.probabilities());
                while (probabilities.size() < levels) {
                    probabilities.add(0.0);
                }
                double confidence = s.confidence() != null ? s.confidence()
                        : probabilities.stream().mapToDouble(Double::doubleValue).max().orElse(0);
                Integer minLevel = q.spec().minLevel();
                yield new DecisionAnswer.Score(s.value(), s.nearestLevel(), q.levels().get(s.nearestLevel()).label(),
                        confidence, List.copyOf(probabilities.subList(0, levels)),
                        confidence >= threshold && (minLevel == null || s.nearestLevel() >= minLevel));
            }
        };
    }

    private static void require(DecisionRenderer.RenderedQuestion q, DecisionSpec.Type type) {
        if (q.type() != type) {
            throw new ModelException(HttpStatus.BAD_GATEWAY, "MODEL_OUTPUT_INVALID",
                    "Question " + q.key() + " was answered with the wrong type");
        }
    }
}
