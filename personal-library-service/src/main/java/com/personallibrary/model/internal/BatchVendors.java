package com.personallibrary.model.internal;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

import org.springframework.stereotype.Component;

import com.personallibrary.model.ModelProperties;
import com.personallibrary.model.VendorProperties;

/**
 * The batch adapters of this installation. As for the online clients, an adapter exists only for a vendor whose API key
 * is configured (the stub always); building one never contacts the vendor.
 */
@Component
class BatchVendors {

    private final Map<String, BatchVendor> vendors = new LinkedHashMap<>();

    BatchVendors(VendorProperties properties, ModelProperties models, StubBatchVendor stub) {
        long cap = models.batch().maxResultMb() * 1024L * 1024L;
        VendorProperties.Vendor anthropic = properties.anthropic();
        VendorProperties.Vendor openai = properties.openai();
        VendorProperties.Vendor voyage = properties.voyage();
        if (anthropic.hasKey()) {
            vendors.put(AnthropicBatchVendor.KEY, new AnthropicBatchVendor(anthropic.apiKey(), anthropic.baseUrl(),
                    anthropic.timeout(), models.batch().anthropicVersion(), cap));
        }
        if (openai.hasKey()) {
            vendors.put(FileBatchVendor.OPENAI.key(), new FileBatchVendor(FileBatchVendor.OPENAI, openai.apiKey(),
                    openai.baseUrl(), openai.timeout(), cap));
        }
        if (voyage.hasKey()) {
            vendors.put(FileBatchVendor.VOYAGE.key(), new FileBatchVendor(FileBatchVendor.VOYAGE, voyage.apiKey(),
                    voyage.baseUrl(), voyage.timeout(), cap));
        }
        vendors.put(StubVendor.KEY, stub);
    }

    Optional<BatchVendor> find(String vendor) {
        return Optional.ofNullable(vendors.get(vendor));
    }
}
