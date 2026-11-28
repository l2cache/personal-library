package com.personallibrary.model.internal;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

import org.springframework.stereotype.Component;

import com.personallibrary.model.EmbeddingGateway;
import com.personallibrary.model.ModelCapabilities;
import com.personallibrary.model.ModelCatalog;
import com.personallibrary.model.ModelOverride;
import com.personallibrary.model.ModelProperties;
import com.personallibrary.model.ModelResolver;
import com.personallibrary.model.ModelRole;
import com.personallibrary.model.ResolvedModel;

@Component
class DefaultEmbeddingGateway implements EmbeddingGateway {

    private final ModelResolver resolver;
    private final ModelCatalog catalog;
    private final VendorRegistry vendors;
    private final LlmCallLog callLog;
    private final ModelProperties.Choice defaultModel;

    DefaultEmbeddingGateway(ModelResolver resolver, ModelCatalog catalog, VendorRegistry vendors, LlmCallLog callLog,
            ModelProperties properties) {
        this.resolver = resolver;
        this.catalog = catalog;
        this.vendors = vendors;
        this.callLog = callLog;
        this.defaultModel = properties.embeddings();
    }

    @Override
    public Result embed(Call call) {
        String vendor = call.vendor() != null ? call.vendor() : defaultModel.vendor();
        String model = call.model() != null ? call.model() : defaultModel.model();
        ResolvedModel resolved = resolver.resolve(ModelRole.EMBEDDINGS, vendor, model, ModelOverride.NONE);
        ModelCapabilities caps = catalog.capabilities(resolved.vendor(), resolved.model());

        LlmCallEntry entry = new LlmCallEntry(call.context(), ModelRole.EMBEDDINGS, "EMBEDDING", resolved);
        Map<String, Object> request = new LinkedHashMap<>();
        request.put("purpose", call.purpose().name());
        request.put("inputCount", call.texts().size());
        request.put("inputChars", call.texts().stream().mapToLong(String::length).sum());
        entry.request(request).parameter("source", resolved.source());
        if (caps.dimensions() != null) {
            entry.parameter("dimensions", caps.dimensions());
        }
        if (resolved.substituted()) {
            entry.parameter("substitution", resolved.substitutionReason());
        }

        Instant started = Instant.now();
        EmbeddingVendor.Response response;
        try {
            response = vendors.embeddings(resolved.vendor()).embed(resolved.model(), caps.dimensions(), call.texts(),
                    call.purpose());
        } catch (RuntimeException e) {
            var failure = VendorErrors.translate(e);
            entry.timing(started, Instant.now()).failed(failure.getMessage());
            callLog.write(entry);
            throw failure;
        }
        Instant finished = Instant.now();
        entry.timing(started, finished).succeeded(response.raw(), null, null, response.usage(),
                response.answeringModel());
        var callId = callLog.write(entry);
        return new Result(callId, response.vectors(), response.dimensions(), response.usage(), resolved,
                finished.toEpochMilli() - started.toEpochMilli());
    }
}
