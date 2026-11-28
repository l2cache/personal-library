package com.personallibrary.shared;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import io.swagger.v3.oas.models.media.Schema;
import org.springdoc.core.customizers.OpenApiCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * OpenAPI conventions for every DTO. Springdoc lists no {@code required} properties by default, which makes the
 * generated TypeScript types optional everywhere. Here every property of every schema is required unless it is
 * declared nullable with {@code @Schema(nullable = true)}.
 */
@Configuration
class OpenApiConfig {

    @Bean
    OpenApiCustomizer requiredUnlessNullable() {
        return openApi -> {
            if (openApi.getComponents() == null || openApi.getComponents().getSchemas() == null) {
                return;
            }
            openApi.getComponents().getSchemas().values().forEach(OpenApiConfig::markRequired);
        };
    }

    @SuppressWarnings("rawtypes")
    private static void markRequired(Schema<?> schema) {
        if (schema.getProperties() == null) {
            return;
        }
        List<String> required = new ArrayList<>(schema.getRequired() == null ? List.of() : schema.getRequired());
        for (var entry : schema.getProperties().entrySet()) {
            Schema property = entry.getValue();
            if (!isNullable(property) && !required.contains(entry.getKey())) {
                required.add(entry.getKey());
            }
        }
        schema.setRequired(required);
    }

    private static boolean isNullable(Schema<?> property) {
        Set<String> types = property.getTypes();
        return Boolean.TRUE.equals(property.getNullable()) || (types != null && types.contains("null"));
    }
}