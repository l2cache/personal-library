package com.personallibrary.model.internal;

import java.util.List;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import com.personallibrary.model.DecisionProperties;
import com.personallibrary.model.ModelCatalog;
import com.personallibrary.model.ModelProperties;
import com.personallibrary.model.ModelResolver;
import com.personallibrary.model.StubDecider;
import com.personallibrary.model.StubResponder;
import com.personallibrary.model.RawCaptureProperties;
import com.personallibrary.model.VendorProperties;

/**
 * Wires the model layer. Spring AI's own auto-configuration is switched off in {@code application.yml}; the vendor
 * clients are created by {@link VendorRegistry} only for vendors with a key.
 */
@Configuration
@EnableConfigurationProperties({ ModelProperties.class, VendorProperties.class, DecisionProperties.class,
        RawCaptureProperties.class })
class ModelConfiguration {

    @Bean
    StubVendor stubVendor(List<StubResponder> responders, org.springframework.beans.factory.ObjectProvider<com.personallibrary.model.StubReranker> rerankers) {
        return new StubVendor(responders, rerankers.orderedStream().toList());
    }

    @Bean
    StubDecisionVendor stubDecisionVendor(List<StubDecider> deciders, DecisionProperties properties) {
        return new StubDecisionVendor(deciders, properties);
    }

    @Bean
    ModelResolver modelResolver(ModelProperties properties, VendorRegistry vendors, ModelCatalog catalog,
            @Value("${personal-library.model-profile:default}") String profile,
            org.springframework.beans.factory.ObjectProvider<com.personallibrary.model.RoleSwitches> switches) {
        return new ModelResolver(properties, vendors, catalog, "stub".equals(profile),
                switches.getIfAvailable(() -> com.personallibrary.model.RoleSwitches.NONE));
    }
}
