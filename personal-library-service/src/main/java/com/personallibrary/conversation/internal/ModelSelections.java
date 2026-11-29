package com.personallibrary.conversation.internal;

import java.util.Map;

import com.personallibrary.conversation.MessageSnapshot.ModelSnapshot;
import com.personallibrary.conversation.ModelSelection;
import com.personallibrary.model.Effort;
import com.personallibrary.model.ModelCapabilities;
import com.personallibrary.model.ModelCatalog;
import com.personallibrary.model.ModelException;
import com.personallibrary.model.ModelOverride;
import com.personallibrary.model.ModelResolver;
import com.personallibrary.model.ModelRole;
import com.personallibrary.model.ParameterMapper;
import com.personallibrary.model.PromptRepository;
import com.personallibrary.shared.ApiException;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

/**
 * Checks a {@link ModelSelection} against the model catalog and turns it into what a call is made with. The model must be
 * a listed generation model; effort and temperature are optional and only reach a model that supports them: what it
 * does not accept is not sent and is recorded as ignored, so the owner sees it and the call log agrees.
 */
@Component
public class ModelSelections {

    /**
     * @param snapshot what is recorded with the message
     * @param override what the generation call receives
     */
    public record Applied(ModelSnapshot snapshot, ModelOverride override) {
    }

    private final ModelCatalog catalog;
    private final ModelResolver resolver;
    private final PromptRepository prompts;

    ModelSelections(ModelCatalog catalog, ModelResolver resolver, PromptRepository prompts) {
        this.catalog = catalog;
        this.resolver = resolver;
        this.prompts = prompts;
    }

    /**
     * Shape and catalog checks of a selection that is stored.
     *
     * @throws ApiException {@code MODEL_SELECTION_INVALID}, {@code MODEL_NOT_IN_CATALOG}, {@code TEMPERATURE_INVALID} (400)
     */
    public void validate(ModelSelection selection) {
        if (selection == null) {
            return;
        }
        boolean vendor = selection.vendor() != null && !selection.vendor().isBlank();
        boolean model = selection.model() != null && !selection.model().isBlank();
        if (vendor != model) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "MODEL_SELECTION_INVALID",
                    "Name both the vendor and the model, or neither");
        }
        if (vendor) {
            ModelCapabilities caps = catalog.capabilities(selection.vendor(), selection.model());
            if (!caps.listed() || !caps.roles().contains(ModelRole.GENERATION)) {
                throw new ApiException(HttpStatus.BAD_REQUEST, "MODEL_NOT_IN_CATALOG",
                        selection.vendor() + "/" + selection.model() + " is not a generation model of the catalog");
            }
        }
        Double temperature = selection.temperature();
        if (temperature != null && (temperature.isNaN() || temperature < 0 || temperature > 2)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "TEMPERATURE_INVALID", "The temperature is between 0 and 2");
        }
    }

    /** The vendor and model a prompt file asks for. */
    public record PromptModel(String vendor, String model) {
    }

    public PromptModel promptModel(String promptId) {
        var doc = prompts.get(promptId);
        return new PromptModel(doc.vendor(), doc.model());
    }

    /** What a call of the prompt is made with for this selection (the prompt's own model when it names none). */
    public Applied apply(ModelSelection selection, String promptId) {
        ModelSelection chosen = selection == null ? ModelSelection.DEFAULT : selection;
        boolean explicit = chosen.vendor() != null;
        String vendor = chosen.vendor();
        String model = chosen.model();
        if (!explicit) {
            var doc = prompts.get(promptId);
            vendor = doc.vendor();
            model = doc.model();
        }
        ModelCapabilities caps = catalog.capabilities(vendor, model);
        Effort effort = chosen.effort();
        ParameterMapper.Applied applied = ParameterMapper.apply(caps, effort, chosen.temperature());
        ModelOverride override = new ModelOverride(explicit ? vendor : null, explicit ? model : null, applied.effort(),
                applied.temperature(), null);
        String willAnswer;
        try {
            var resolved = resolver.resolve(ModelRole.GENERATION, vendor, model, override);
            willAnswer = resolved.vendor() + "/" + resolved.model();
        } catch (ModelException e) {
            willAnswer = null;
        }
        Map<String, Object> ignored = applied.ignored();
        ModelSnapshot snapshot = new ModelSnapshot(vendor, model, effort == null ? null : effort.key(),
                chosen.temperature(), applied.effort() == null ? null : applied.effort().key(), applied.temperature(),
                ignored, willAnswer);
        return new Applied(snapshot, override);
    }
}
