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
import com.personallibrary.model.MediaAttachment;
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
import com.personallibrary.model.TokenUsage;

import tools.jackson.databind.json.JsonMapper;
import com.personallibrary.shared.SafeText;

/**
 * Renders the prompt file, resolves the vendor, calls it and writes the call log. Every request leaves one
 * {@code llm_call} row: also a request that fails before any vendor is called (unknown or invalid prompt, wrong
 * variables, a vendor without key), and also a stream that was cut short.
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
        Instant started = Instant.now();
        String vendorName = call.overrides().vendor() != null ? call.overrides().vendor() : "unknown";
        String modelName = call.overrides().model() != null ? call.overrides().model() : "unknown";
        LlmCallEntry entry = new LlmCallEntry(call.context(), ModelRole.GENERATION, mode(mode, batchId),
                new ResolvedModel(vendorName, modelName, vendorName, modelName, "unresolved", null))
                .batch(batchId, customId);
        entry.startedAt = started;
        entry.request.put("promptId", call.promptId());
        entry.request.put("variables", new TreeSet<>(call.variables().keySet()));
        try {
            return execute(call, entry, started, sink, tools, maxRounds);
        } catch (RuntimeException e) {
            if (entry.logged) {
                throw e;
            }
            ModelException failure = VendorErrors.translate(e);
            entry.timing(started, Instant.now()).failed(LlmCallEntry.describe(failure));
            record(entry);
            log.warn("Model call {} ({}) failed before reaching a vendor: {}", entry.id, entry.where(),
                    failure.getMessage());
            throw failure;
        }
    }

    private GenerationResult execute(PromptCall call, LlmCallEntry entry, Instant started, Consumer<String> sink,
            List<GenerationTool> tools, int maxRounds) {
        Prepared prepared = prepare(call, entry, tools, maxRounds);
        PromptDocument doc = prepared.doc();
        ResolvedModel resolved = prepared.resolved();
        String schema = prepared.schema();
        GenerationVendor vendor = vendors.generation(resolved.vendor());
        GenerationVendor.Request vendorRequest = prepared.request();

        Instant vendorStarted = Instant.now();
        GenerationVendor.Response response = callVendor(vendor, vendorRequest, sink, entry, started);

        String answer = schema == null ? ModelOutput.text(response.text()) : ModelOutput.json(response.text());
        Instant finished = Instant.now();
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("finishReason", response.finishReason());
        // The call log keeps the vendor's raw text on purpose; only the answer handed to callers is cleaned.
        entry.timing(started, finished).succeeded(response.raw(), result, response.text(), response.usage(),
                response.answeringModel());
        String structured = null;
        if (schema != null) {
            List<String> violations = violations(schema, answer);
            if (!violations.isEmpty()) {
                result.put("structured", false);
                ModelException invalid = new ModelException(HttpStatus.BAD_GATEWAY, "MODEL_OUTPUT_INVALID",
                        "The model's answer does not satisfy the output schema: " + String.join("; ", violations),
                        response.finishReason());
                entry.failed(LlmCallEntry.describe(invalid));
                record(entry);
                throw invalid;
            }
            structured = answer;
            result.put("structured", true);
        }
        UUID callId = record(entry);
        return new GenerationResult(callId, answer, structured, response.usage(), resolved,
                response.answeringModel(), doc.version(), doc.revisionId(),
                finished.toEpochMilli() - vendorStarted.toEpochMilli(), response.finishReason());
    }

    /** What a request needs before a vendor is called; the entry has received the logical request and parameters. */
    record Prepared(PromptDocument doc, ResolvedModel resolved, GenerationVendor.Request request, String schema) {
    }

    /**
     * Renders the prompt, resolves the model, applies the capabilities and fills {@code entry} with the request and
     * parameters, without calling a vendor. Also used to prepare a request for a vendor batch.
     */
    Prepared prepare(PromptCall call, LlmCallEntry entry, List<GenerationTool> tools, int maxRounds) {
        PromptDocument doc = prompts.get(call.promptId());
        entry.prompt(doc);
        entry.model = new ResolvedModel(doc.vendor(), doc.model(), doc.vendor(), doc.model(), "unresolved", null);
        if (doc.role() != ModelRole.GENERATION) {
            throw new ModelException(HttpStatus.BAD_REQUEST, "PROMPT_WRONG_ROLE",
                    "Prompt " + doc.id() + " has role " + doc.role().key() + ", not generation");
        }
        checkVariables(doc, call.variables());
        String system;
        String user;
        try {
            PromptTemplates.Sections sections = PromptTemplates.sections(doc.body());
            system = sections.system().isEmpty() ? "" : PromptTemplates.render(sections.system(), call.variables());
            user = PromptTemplates.render(sections.user(), call.variables());
        } catch (RuntimeException e) {
            throw new ModelException(HttpStatus.INTERNAL_SERVER_ERROR, "PROMPT_RENDER_FAILED",
                    "Prompt " + doc.id() + " could not be rendered: " + e.getMessage());
        }
        entry.request.put("system", system);
        entry.request.put("user", user);
        String schema = null;
        Object schemaPath = doc.frontmatter().get("output-schema");
        if (schemaPath != null) {
            schema = prompts.resource(String.valueOf(schemaPath)).orElseThrow(() -> new ModelException(
                    HttpStatus.INTERNAL_SERVER_ERROR, "PROMPT_INVALID", "Schema file of " + doc.id() + " is missing"));
            schema = OutputSchemas.withEnums(json, schema, call.schemaEnums());
            entry.request.put("outputSchema", json.readTree(schema));
        }
        if (!tools.isEmpty()) {
            entry.request.put("tools", tools.stream().map(GenerationTool::name).toList());
            entry.request.put("maxToolRounds", maxRounds);
        }

        ResolvedModel resolved = resolver.resolve(ModelRole.GENERATION, doc.vendor(), doc.model(),
                call.overrides());
        entry.model = resolved;
        ModelCapabilities caps = catalog.capabilities(resolved.vendor(), resolved.model());
        Effort requestedEffort = call.overrides().effort() != null ? call.overrides().effort()
                : doc.frontmatter().get("effort") == null ? null
                        : Effort.fromKey(String.valueOf(doc.frontmatter().get("effort")));
        ParameterMapper.Applied applied = ParameterMapper.apply(caps, requestedEffort,
                call.overrides().temperature());
        Integer maxTokens = call.overrides().maxTokens() != null ? call.overrides().maxTokens()
                : (Integer) doc.frontmatter().get("max-tokens");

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

        if (schema != null && !caps.structuredOutput()) {
            throw new ModelException(HttpStatus.BAD_REQUEST, "MODEL_CAPABILITY_MISSING",
                    resolved.model() + " does not support structured output");
        }
        if (!tools.isEmpty() && !caps.tools()) {
            throw new ModelException(HttpStatus.BAD_REQUEST, "MODEL_CAPABILITY_MISSING",
                    resolved.model() + " does not support tools");
        }
        List<MediaAttachment> attachments = call.attachments();
        if (!attachments.isEmpty()) {
            // The log keeps what was attached (type, size, SHA-256, source), never the bytes.
            entry.request.put("attachments", attachments.stream().map(MediaAttachment::describe).toList());
            if (!caps.vision()) {
                List<Object> ignored = new ArrayList<>();
                if (entry.parameters.get("ignored") instanceof List<?> previous) {
                    ignored.addAll(previous);
                }
                ignored.add("attachments: " + resolved.model() + " has no image input");
                entry.parameter("ignored", ignored);
                attachments = List.of();
            }
        }
        GenerationVendor.Request vendorRequest = new GenerationVendor.Request(doc.id(), call.variables(),
                resolved.model(), system, user, maxTokens, applied.effort(), applied.temperature(), schema, cleaned(tools),
                maxRounds, attachments);

        return new Prepared(doc, resolved, vendorRequest, schema);
    }

    /** The tools with handlers that receive the model's arguments without U+0000 (a tool stores or searches them). */
    private static List<GenerationTool> cleaned(List<GenerationTool> tools) {
        return tools.stream().map(t -> new GenerationTool(t.name(), t.description(), t.inputSchemaJson(),
                arguments -> SafeText.forVendor(t.handler().apply(ModelOutput.json(arguments))))).toList();
    }

    /** Calls the vendor; a failure is logged here, with whatever a stream had delivered, and rethrown. */
    private GenerationVendor.Response callVendor(GenerationVendor vendor, GenerationVendor.Request request,
            Consumer<String> sink, LlmCallEntry entry, Instant started) {
        StringBuilder delivered = new StringBuilder();
        RuntimeException[] sinkFailure = new RuntimeException[1];
        Consumer<String> guarded = sink == null ? null : delta -> {
            try {
                sink.accept(ModelOutput.text(delta)); // the consumer never sees U+0000; the log row keeps the raw delta
            } catch (RuntimeException e) {
                sinkFailure[0] = e;
                throw e;
            }
            delivered.append(delta);
        };
        try {
            return guarded != null ? vendor.stream(request, guarded) : vendor.call(request);
        } catch (RuntimeException caught) {
            RuntimeException e = caught;
            if (e instanceof VendorFailure failed) {
                // What the vendor was sent and answered before it failed belongs in the row.
                entry.rawResponse(failed.raw());
                e = failed.original();
            }
            StreamInterruptedException interrupted = e instanceof StreamInterruptedException s ? s : null;
            Throwable cause = interrupted != null ? interrupted.getCause() : e;
            RuntimeException original = cause instanceof RuntimeException r ? r : e;
            if (sink != null) {
                entry.partial(interrupted == null ? null : interrupted.raw(), delivered.toString(),
                        interrupted == null ? TokenUsage.NONE : interrupted.usage(),
                        interrupted == null ? null : interrupted.answeringModel());
            }
            entry.timing(started, Instant.now());
            if (sinkFailure[0] != null) {
                entry.cancelled("The consumer of the stream failed: " + sinkFailure[0]);
                record(entry);
                throw sinkFailure[0];
            }
            ModelException failure = VendorErrors.translate(original);
            entry.failed(LlmCallEntry.describe(failure));
            record(entry);
            log.warn("Model call {} ({}) failed: {}", entry.id, entry.where(), failure.getMessage(), failure.getCause());
            throw failure;
        }
    }

    private List<String> violations(String schema, String answer) {
        try {
            json.readTree(answer);
        } catch (RuntimeException e) {
            return List.of("the answer is not valid JSON: " + e.getMessage());
        }
        try {
            return OutputSchemaValidator.violations(schema, answer);
        } catch (RuntimeException e) {
            return List.of("the output schema could not be applied: " + e.getMessage());
        }
    }

    private static String mode(String mode, UUID batchId) {
        return batchId != null ? "BATCH" : mode;
    }

    private static void checkVariables(PromptDocument doc, Map<String, Object> given) {
        PromptVariables.check(doc, given);
    }

    /** Hands the row to the call log once; a failure to store it is logged there and never thrown. */
    private java.util.UUID record(LlmCallEntry entry) {
        entry.logged = true;
        return callLog.writeQuietly(entry);
    }
}
