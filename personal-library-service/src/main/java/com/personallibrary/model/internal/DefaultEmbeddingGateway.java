package com.personallibrary.model.internal;

import java.time.Instant;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

import com.personallibrary.model.EmbeddingGateway;
import com.personallibrary.model.ModelCapabilities;
import com.personallibrary.model.ModelCatalog;
import com.personallibrary.model.ModelException;
import com.personallibrary.model.ModelOverride;
import com.personallibrary.model.ModelProperties;
import com.personallibrary.model.ModelResolver;
import com.personallibrary.model.ModelRole;
import com.personallibrary.model.ResolvedModel;
import com.personallibrary.shared.SafeText;

/** Embeds texts and logs one {@code EMBEDDING} row per request, including requests that fail before the vendor. */
@Component
class DefaultEmbeddingGateway implements EmbeddingGateway {

    private static final Logger log = LoggerFactory.getLogger(DefaultEmbeddingGateway.class);

    private final ModelResolver resolver;
    private final ModelCatalog catalog;
    private final VendorRegistry vendors;
    private final LlmCallLog callLog;
    private final ModelProperties.Choice defaultModel;
    private final boolean verbatim;

    DefaultEmbeddingGateway(ModelResolver resolver, ModelCatalog catalog, VendorRegistry vendors, LlmCallLog callLog,
            ModelProperties properties, com.personallibrary.model.RawCaptureProperties rawCapture) {
        this.verbatim = rawCapture.storeEmbeddingPayloads();
        this.resolver = resolver;
        this.catalog = catalog;
        this.vendors = vendors;
        this.callLog = callLog;
        this.defaultModel = properties.embeddings();
    }

    @Override
    public ModelInfo defaultModel() {
        if (defaultModel == null || defaultModel.vendor() == null || defaultModel.model() == null) {
            throw new ModelException(HttpStatus.INTERNAL_SERVER_ERROR, "MODEL_NOT_IN_CATALOG",
                    "No embedding model is configured");
        }
        return resolve(defaultModel.vendor(), defaultModel.model());
    }

    @Override
    public ModelInfo resolve(String vendor, String model) {
        ResolvedModel resolved = resolver.resolve(ModelRole.EMBEDDINGS, vendor, model, ModelOverride.NONE);
        Integer dimensions = dimensions(resolved);
        if (dimensions == null) {
            throw new ModelException(HttpStatus.INTERNAL_SERVER_ERROR, "MODEL_NOT_IN_CATALOG",
                    "The catalog names no vector size for " + resolved.vendor() + "/" + resolved.model());
        }
        return new ModelInfo(resolved.vendor(), resolved.model(), dimensions, resolved.vendorRequested(),
                resolved.modelRequested());
    }

    @Override
    public Limits limits(String vendor, String model) {
        // Voyage: 1,000 texts per request, tokens per request by model (docs.voyageai.com/reference/embeddings-api)
        return switch (vendor) {
            case "voyage" -> switch (model) {
                case "voyage-4-lite" -> new Limits(1000, 1_000_000, 32_000);
                case "voyage-4-large" -> new Limits(1000, 120_000, 32_000);
                case "voyage-4" -> new Limits(1000, 320_000, 32_000);
                default -> new Limits(1000, 120_000, 32_000); // an unknown Voyage model: the smallest known
            };
            case "openai" -> new Limits(2048, 300_000, 8_191);
            default -> new Limits(1000, 100_000, 8_000);
        };
    }

    /** The model a batch of embeddings goes to, after substitution, and its vector size. */
    record Resolved(ResolvedModel model, Integer dimensions) {
    }

    Resolved resolveForBatch(String vendor, String model) {
        ResolvedModel resolved = resolver.resolve(ModelRole.EMBEDDINGS, vendor, model, ModelOverride.NONE);
        return new Resolved(resolved, dimensions(resolved));
    }

    /** The vector size of the resolved model; the stub stands in for the requested model, so it has that size. */
    private Integer dimensions(ResolvedModel resolved) {
        Integer dimensions = catalog.capabilities(resolved.vendor(), resolved.model()).dimensions();
        if ("stub".equals(resolved.vendor()) && !"stub".equals(resolved.vendorRequested())) {
            Integer requested = catalog.capabilities(resolved.vendorRequested(), resolved.modelRequested())
                    .dimensions();
            dimensions = requested != null ? requested : dimensions;
        }
        return dimensions;
    }

    @Override
    public Result embed(Call call) {
        Instant started = Instant.now();
        String vendor = call.vendor() != null ? call.vendor() : defaultModel.vendor();
        String model = call.model() != null ? call.model() : defaultModel.model();
        LlmCallEntry entry = new LlmCallEntry(call.context(), ModelRole.EMBEDDINGS, "EMBEDDING",
                new ResolvedModel(String.valueOf(vendor), String.valueOf(model), String.valueOf(vendor),
                        String.valueOf(model), "unresolved", null));
        entry.startedAt = started;
        entry.request.put("purpose", call.purpose().name());
        entry.request.put("inputCount", call.texts().size());
        entry.request.put("inputs", verbatim ? call.texts() : EmbeddingPayloads.inputs(call));
        try {
            return execute(call, entry, started, vendor, model);
        } catch (RuntimeException e) {
            if (entry.logged) {
                throw e;
            }
            RuntimeException original = e;
            if (e instanceof VendorFailure failed) {
                entry.rawResponse(compact(failed.raw(), call));
                original = failed.original();
            }
            ModelException failure = VendorErrors.translate(original);
            entry.timing(started, Instant.now()).failed(LlmCallEntry.describe(failure));
            record(entry);
            log.warn("Embedding call {} failed: {}", entry.id, failure.getMessage(), failure.getCause());
            throw failure;
        }
    }

    private Result execute(Call call, LlmCallEntry entry, Instant started, String vendor, String model) {
        if (vendor == null || model == null) {
            throw new ModelException(HttpStatus.INTERNAL_SERVER_ERROR, "MODEL_NOT_IN_CATALOG",
                    "No embedding model is configured");
        }
        ResolvedModel resolved = resolver.resolve(ModelRole.EMBEDDINGS, vendor, model, ModelOverride.NONE);
        entry.model = resolved;
        entry.parameter("source", resolved.source());
        // The stub vendor stands in for the requested model, so it produces vectors of that model's size.
        Integer dimensions = dimensions(resolved);
        if (dimensions != null) {
            entry.parameter("dimensions", dimensions);
        }
        if (resolved.substituted()) {
            entry.parameter("substitution", resolved.substitutionReason());
        }

        EmbeddingVendor.Response response = vendors.embeddings(resolved.vendor()).embed(resolved.model(),
                dimensions, SafeText.forVendor(call.texts()), call.purpose());
        Instant finished = Instant.now();
        Map<String, Object> result = Map.of("dimensions", response.dimensions(), "vectors", response.vectors().size());
        entry.timing(started, finished).succeeded(compact(response.raw(), call), result, null, response.usage(),
                response.answeringModel());
        var callId = record(entry);
        return new Result(callId, response.vectors(), response.dimensions(), response.usage(), resolved,
                finished.toEpochMilli() - started.toEpochMilli());
    }

    private Object compact(Object raw, Call call) {
        if (verbatim || !(raw instanceof Map<?, ?>)) {
            return raw;
        }
        @SuppressWarnings("unchecked")
        Map<String, Object> map = (Map<String, Object>) raw;
        return EmbeddingPayloads.compact(map, call);
    }

    /** Hands the row to the call log once; a failure to store it is logged there and never thrown. */
    private java.util.UUID record(LlmCallEntry entry) {
        entry.logged = true;
        return callLog.writeQuietly(entry);
    }
}
