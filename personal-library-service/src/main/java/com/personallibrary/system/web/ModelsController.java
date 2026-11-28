package com.personallibrary.system.web;

import java.util.Map;
import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.personallibrary.model.CallContext;
import com.personallibrary.model.ClassificationGateway;
import com.personallibrary.model.DecisionAnswer;
import com.personallibrary.model.DecisionCall;
import com.personallibrary.model.DecisionOutcome;
import com.personallibrary.model.GenerationGateway;
import com.personallibrary.model.GenerationResult;
import com.personallibrary.model.ModelException;
import com.personallibrary.model.ModelOverride;
import com.personallibrary.model.ModelRole;
import com.personallibrary.model.ModelStatus;
import com.personallibrary.model.ModelsOverview;
import com.personallibrary.model.PromptCall;
import com.personallibrary.shared.ApiException;

import io.swagger.v3.oas.annotations.media.Schema;

/** Which vendors and models are available, and a button-sized test call. */
@RestController
@RequestMapping(path = "/api/models", produces = MediaType.APPLICATION_JSON_VALUE)
class ModelsController {

    /** @param vendor requested vendor; the model defaults to the first catalog model of the vendor */
    record ModelTestRequest(@Schema(nullable = true) String role, @Schema(nullable = true) String vendor,
            @Schema(nullable = true) String model) {
    }

    record ModelTestResult(boolean ok, @Schema(nullable = true) UUID callId,
            @Schema(nullable = true) String vendorRequested, @Schema(nullable = true) String modelRequested,
            @Schema(nullable = true) String vendor, @Schema(nullable = true) String model, boolean substituted,
            @Schema(nullable = true) String text, @Schema(nullable = true) Integer inputTokens,
            @Schema(nullable = true) Integer outputTokens, @Schema(nullable = true) Long latencyMs,
            @Schema(nullable = true) Integer promptVersion, @Schema(nullable = true) String errorCode,
            @Schema(nullable = true) String error) {
    }

    private final ModelStatus status;
    private final GenerationGateway generation;
    private final ClassificationGateway classification;

    ModelsController(ModelStatus status, GenerationGateway generation, ClassificationGateway classification) {
        this.status = status;
        this.generation = generation;
        this.classification = classification;
    }

    @GetMapping
    ModelsOverview overview() {
        return status.overview();
    }

    @PostMapping(path = "/test", consumes = MediaType.APPLICATION_JSON_VALUE)
    ModelTestResult test(@RequestBody ModelTestRequest request) {
        if (request.role() != null && !request.role().equals(ModelRole.GENERATION.key())
                && !request.role().equals(ModelRole.CLASSIFICATION.key())) {
            throw new ModelException(HttpStatus.BAD_REQUEST, "MODEL_TEST_UNSUPPORTED",
                    "Only the generation and classification roles can be tested");
        }
        ModelOverride override = request.vendor() == null ? ModelOverride.NONE
                : ModelOverride.model(request.vendor(), request.model());
        if (ModelRole.CLASSIFICATION.key().equals(request.role())) {
            return testDecision(request, override);
        }
        PromptCall call = PromptCall.of("system/ping", Map.of("word", "pong"), CallContext.of("settings.test-model"))
                .withOverrides(override);
        try {
            GenerationResult r = generation.complete(call);
            return new ModelTestResult(true, r.callId(), r.model().vendorRequested(), r.model().modelRequested(),
                    r.model().vendor(), r.answeringModel() != null ? r.answeringModel() : r.model().model(),
                    r.model().substituted(), r.text(), r.usage().input(), r.usage().output(), r.latencyMs(),
                    r.promptVersion(), null, null);
        } catch (ApiException e) {
            return new ModelTestResult(false, null, request.vendor(), request.model(), null, null, false, null, null,
                    null, null, null, e.code(), e.getMessage());
        }
    }

    /** Runs the {@code system/ping-decision} file: one yes-no, one choice and one score question. */
    private ModelTestResult testDecision(ModelTestRequest request, ModelOverride override) {
        DecisionCall call = DecisionCall.of("system/ping-decision",
                Map.of("message", "I was charged twice for my subscription this month. Please refund the extra "
                        + "charge today."),
                CallContext.of("settings.test-model")).withOverrides(override);
        try {
            DecisionOutcome r = classification.decide(call);
            return new ModelTestResult(true, r.callId(), r.resolved().vendorRequested(),
                    r.resolved().modelRequested(), r.resolved().vendor(), r.model(), r.resolved().substituted(),
                    summary(r), r.usage().input(), r.usage().output(), r.latencyMs(), r.promptVersion(), null, null);
        } catch (ApiException e) {
            return new ModelTestResult(false, null, request.vendor(), request.model(), null, null, false, null, null,
                    null, null, null, e.code(), e.getMessage());
        }
    }

    private static String summary(DecisionOutcome outcome) {
        StringBuilder text = new StringBuilder();
        if (outcome.yesNo("billing") instanceof DecisionAnswer.YesNo y) {
            text.append("billing: ").append(y.accepted() ? "yes" : "no").append(" (").append(round(y.probability()))
                    .append(")");
        }
        if (outcome.choice("tone") instanceof DecisionAnswer.Choice c) {
            text.append("; tone: ").append(c.option()).append(" (").append(round(c.confidence())).append(")");
        }
        if (outcome.score("urgency") instanceof DecisionAnswer.Score s) {
            text.append("; urgency: ").append(s.levelLabel()).append(" (").append(round(s.value())).append(")");
        }
        return text.toString();
    }

    private static String round(double value) {
        return String.format(java.util.Locale.ROOT, "%.2f", value);
    }
}
