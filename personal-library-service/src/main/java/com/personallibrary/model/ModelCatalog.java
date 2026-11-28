package com.personallibrary.model;

import java.util.List;
import java.util.Optional;

import org.springframework.stereotype.Component;

/** The configured list of selectable models with their capabilities ({@code personal-library.models.catalog}). */
@Component
public class ModelCatalog {

    private final List<ModelCapabilities> entries;

    ModelCatalog(ModelProperties properties) {
        this.entries = properties.catalog().stream().map(ModelCapabilities::from).toList();
    }

    public List<ModelCapabilities> all() {
        return entries;
    }

    public ModelCapabilities capabilities(String vendor, String model) {
        return entries.stream().filter(e -> e.vendor().equals(vendor) && e.model().equals(model)).findFirst()
                .orElseGet(() -> ModelCapabilities.unknown(vendor, model));
    }

    /** The first catalog model of {@code vendor} that serves {@code role}. */
    public Optional<String> defaultModel(String vendor, ModelRole role) {
        return entries.stream().filter(e -> e.vendor().equals(vendor) && e.roles().contains(role))
                .map(ModelCapabilities::model).findFirst();
    }
}
