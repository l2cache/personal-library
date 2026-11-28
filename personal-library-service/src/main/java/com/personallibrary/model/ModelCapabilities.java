package com.personallibrary.model;

import java.util.List;
import java.util.Set;

/**
 * What a model accepts. A model missing from the catalog gets {@link #unknown}: nothing optional is sent to it.
 *
 * @param effortLevels levels the vendor accepts; empty when effort is unsupported
 * @param dimensions   vector size of an embedding model, null otherwise
 * @param vision       accepts images in the user message ({@link MediaAttachment})
 */
public record ModelCapabilities(String vendor, String model, boolean listed, Set<ModelRole> roles,
        boolean supportsEffort, Set<Effort> effortLevels, boolean supportsTemperature, Integer contextWindow,
        boolean structuredOutput, boolean tools, Integer dimensions, boolean vision) {

    public ModelCapabilities(String vendor, String model, boolean listed, Set<ModelRole> roles,
            boolean supportsEffort, Set<Effort> effortLevels, boolean supportsTemperature, Integer contextWindow,
            boolean structuredOutput, boolean tools, Integer dimensions) {
        this(vendor, model, listed, roles, supportsEffort, effortLevels, supportsTemperature, contextWindow,
                structuredOutput, tools, dimensions, false);
    }

    public static ModelCapabilities unknown(String vendor, String model) {
        return new ModelCapabilities(vendor, model, false, Set.of(), false, Set.of(), false, null, false, false,
                null, false);
    }

    static ModelCapabilities from(ModelProperties.CatalogEntry e) {
        List<Effort> levels = e.effortLevels() == null ? List.of() : e.effortLevels();
        return new ModelCapabilities(e.vendor(), e.model(), true,
                e.roles() == null ? Set.of() : Set.copyOf(e.roles()), e.supportsEffort(), Set.copyOf(levels),
                e.supportsTemperature(), e.contextWindow(), e.structuredOutput(), e.tools(), e.dimensions(), e.vision());
    }
}
