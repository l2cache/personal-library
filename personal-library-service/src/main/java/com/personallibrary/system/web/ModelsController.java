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

    ModelsController(ModelStatus status, GenerationGateway generation) {
        this.status = status;
        this.generation = generation;
    }

    @GetMapping
    ModelsOverview overview() {
        return status.overview();
    }

    @PostMapping(path = "/test", consumes = MediaType.APPLICATION_JSON_VALUE)
    ModelTestResult test(@RequestBody ModelTestRequest request) {
        if (request.role() != null && !request.role().equals(ModelRole.GENERATION.key())) {
            throw new ModelException(HttpStatus.BAD_REQUEST, "MODEL_TEST_UNSUPPORTED",
                    "Only the generation role can be tested");
        }
        ModelOverride override = request.vendor() == null ? ModelOverride.NONE
                : ModelOverride.model(request.vendor(), request.model());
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
}
