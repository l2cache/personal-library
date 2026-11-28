package com.personallibrary.model.internal;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.function.Consumer;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

import com.personallibrary.model.Effort;
import com.personallibrary.model.GenerationGateway;
import com.personallibrary.model.GenerationResult;
import com.personallibrary.model.GenerationTool;
import com.personallibrary.model.ModelCapabilities;
import com.personallibrary.model.ModelCatalog;
import com.personallibrary.model.ModelException;
import com.personallibrary.model.ModelResolver;
import com.personallibrary.model.ModelRole;
import com.personallibrary.model.ParameterMapper;
import com.personallibrary.model.PromptCall;
import com.personallibrary.model.PromptDocument;
import com.personallibrary.model.PromptRepository;
import com.personallibrary.model.ResolvedModel;

import tools.jackson.databind.json.JsonMapper;

/**
 * Renders the prompt file, resolves the vendor, calls it and writes the call log. Every request, successful or not,
 * leaves one {@code llm_call} row.
 */
@Component
class DefaultGenerationGateway implements GenerationGateway {

    private static final Logger log = LoggerFactory.getLogger(DefaultGenerationGateway.class);

    private final PromptRepository prompts;
    private final ModelResolver resolver;
    private final ModelCatalog catalog;
    private final VendorRegistry vendors;
    private final LlmCallLog callLog;
    private final JsonMapper json;

    DefaultGenerationGateway(PromptRepository prompts, ModelResolver resolver, ModelCatalog catalog,
            VendorRegistry vendors, LlmCallLog callLog, JsonMapper json) {
        this.prompts = prompts;
        this.resolver = resolver;
        this.catalog = catalog;
        this.vendors = vendors;
        this.callLog = callLog;
        this.json = json;
    }

    @Override
    public GenerationResult complete(PromptCall call) {
        return run(call, "ONLINE", null, List.of(), 0, null, null);
    }

    @Override
    public GenerationResult stream(PromptCall call, Consumer<String> sink) {
        return run(call, "STREAM", sink, List.of(), 0, null, null);
    }

    @Override
    public GenerationResult withTools(PromptCall call, List<GenerationTool> tools, int maxRounds) {
        return run(call, "ONLINE", null, tools, maxRounds, null, null);
    }

    /** The shared path of online, streamed, tool and batch-item calls. */
    GenerationResult run(PromptCall call, String mode, Consumer<String> sink, List<GenerationTool> tools,
            int maxRounds, UUID batchId, String customId) {
        PromptDocument doc = prompts.get(call.promptId());
        if (doc.role() != ModelRole.GENERATION) {
            throw new ModelException(HttpStatus.BAD_REQUEST, "PROMPT_WRONG_ROLE",
                    "Prompt " + doc.id() + " has role " + doc.role().key() + ", not generation");
        }
        checkVariables(doc, call.variables());
        PromptTemplates.Sections sections = PromptTemplates.sections(doc.body());
        String system;
        String user;
        try {
            system = sections.system().isEmpty() ? "" : PromptTemplates.render(sections.system(), call.variables());
            user = PromptTemplates.render(sections.user(), call.variables());
        } catch (RuntimeException e) {
            throw new ModelException(HttpStatus.INTERNAL_SERVER_ERROR, "PROMPT_RENDER_FAILED",
                    "Prompt " + doc.id() + " could not be rendered: " + e.getMessage());
        }
        String schema = null;
        Object schemaPath = doc.frontmatter().get("output-schema");
        if (schemaPath != null) {
            schema = prompts.resource(String.valueOf(schemaPath)).orElseThrow(() -> new ModelException(
                    HttpStatus.INTERNAL_SERVER_ERROR, "PROMPT_INVALID", "Schema file of " + doc.id() + " is missing"));
        }

        ResolvedModel resolved = resolver.resolve(ModelRole.GENERATION, doc.vendor(), doc.model(),
                call.overrides());
        ModelCapabilities caps = catalog.capabilities(resolved.vendor(), resolved.model());
        Effort requestedEffort = call.overrides().effort() != null ? call.overrides().effort()
                : doc.frontmatter().get("effort") == null ? null
                        : Effort.fromKey(String.valueOf(doc.frontmatter().get("effort")));
        ParameterMapper.Applied applied = ParameterMapper.apply(caps, requestedEffort,
                call.overrides().temperature());
        Integer maxTokens = call.overrides().maxTokens() != null ? call.overrides().maxTokens()
                : (Integer) doc.frontmatter().get("max-tokens");

        LlmCallEntry entry = new LlmCallEntry(call.context(), ModelRole.GENERATION, mode(mode, batchId), resolved)
                .prompt(doc).batch(batchId, customId);
        entry.parameter("source", resolved.source()).parameter("maxTokens", maxTokens);
        if (applied.effort() != null) {
            entry.parameter("effort", applied.effort().key());
        }
        if (applied.temperature() != null) {
            entry.parameter("temperature", applied.temperature());
        }
        if (!applied.ignored().isEmpty()) {
            entry.parameter("ignored", applied.ignored());
        }
        if (resolved.substituted()) {
            entry.parameter("substitution", resolved.substitutionReason());
        }
        Map<String, Object> request = new LinkedHashMap<>();
        request.put("promptId", doc.id());
        request.put("variables", new TreeSet<>(call.variables().keySet()));
        request.put("system", system);
        request.put("user", user);
        if (schema != null) {
            request.put("outputSchema", json.readTree(schema));
        }
        if (!tools.isEmpty()) {
            request.put("tools", tools.stream().map(GenerationTool::name).toList());
            request.put("maxToolRounds", maxRounds);
        }
        entry.request(request);

        Instant started = Instant.now();
        GenerationVendor.Response response;
        try {
            if (schema != null && !caps.structuredOutput()) {
                throw new ModelException(HttpStatus.BAD_REQUEST, "MODEL_CAPABILITY_MISSING",
                        resolved.model() + " does not support structured output");
            }
            if (!tools.isEmpty() && !caps.tools()) {
                throw new ModelException(HttpStatus.BAD_REQUEST, "MODEL_CAPABILITY_MISSING",
                        resolved.model() + " does not support tools");
            }
            GenerationVendor vendor = vendors.generation(resolved.vendor());
            GenerationVendor.Request vendorRequest = new GenerationVendor.Request(doc.id(), call.variables(),
                    resolved.model(), system, user, maxTokens, applied.effort(), applied.temperature(), schema,
                    tools, maxRounds);
            response = sink != null ? vendor.stream(vendorRequest, sink) : vendor.call(vendorRequest);
        } catch (RuntimeException e) {
            ModelException failure = VendorErrors.translate(e);
            entry.timing(started, Instant.now()).failed(failure.getMessage());
            callLog.write(entry);
            log.warn("Model call {} failed: {}", entry.id(), failure.getMessage(), failure.getCause());
            throw failure;
        }

        Instant finished = Instant.now();
        String structured = null;
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("finishReason", response.finishReason());
        entry.timing(started, finished).succeeded(response.raw(), result, response.text(), response.usage(),
                response.answeringModel());
        if (schema != null) {
            try {
                json.readTree(response.text());
                structured = response.text();
                result.put("structured", true);
            } catch (RuntimeException e) {
                entry.failed("The answer is not valid JSON: " + e.getMessage());
                callLog.write(entry);
                throw new ModelException(HttpStatus.BAD_GATEWAY, "MODEL_OUTPUT_INVALID",
                        "The model's answer is not valid JSON");
            }
        }
        UUID callId = callLog.write(entry);
        return new GenerationResult(callId, response.text(), structured, response.usage(), resolved,
                response.answeringModel(), doc.version(), doc.revisionId(), finished.toEpochMilli() - started.toEpochMilli());
    }

    private static String mode(String mode, UUID batchId) {
        return batchId != null ? "BATCH" : mode;
    }

    private static void checkVariables(PromptDocument doc, Map<String, Object> given) {
        Set<String> declared = Set.copyOf(doc.variables());
        List<String> problems = new ArrayList<>();
        declared.stream().filter(v -> !given.containsKey(v)).sorted().forEach(v -> problems.add("missing " + v));
        given.keySet().stream().filter(v -> !declared.contains(v)).sorted()
                .forEach(v -> problems.add("undeclared " + v));
        if (!problems.isEmpty()) {
            throw new ModelException(HttpStatus.BAD_REQUEST, "PROMPT_VARIABLES_MISMATCH",
                    "Variables of " + doc.id() + " do not match its declaration: " + String.join(", ", problems));
        }
    }
}
