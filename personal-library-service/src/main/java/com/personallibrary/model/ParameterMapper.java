package com.personallibrary.model;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Decides which optional parameters a model really receives. Anything requested but not applied is reported in
 * {@link Applied#ignored()} and stored in the call log under {@code parameters.ignored}.
 */
public final class ParameterMapper {

    private ParameterMapper() {
    }

    /**
     * @param effort      effort to send, null when none is sent
     * @param temperature temperature to send, null when none is sent
     * @param ignored     parameter name to a description of what was requested and why it was not applied as is
     */
    public record Applied(Effort effort, Double temperature, Map<String, Object> ignored) {
    }

    public static Applied apply(ModelCapabilities caps, Effort requestedEffort, Double requestedTemperature) {
        Map<String, Object> ignored = new LinkedHashMap<>();
        Effort effort = null;
        if (requestedEffort != null) {
            if (!caps.supportsEffort() || caps.effortLevels().isEmpty()) {
                ignored.put("effort", Map.of("requested", requestedEffort.name(),
                        "reason", "the model does not support effort"));
            } else {
                effort = nearestSupported(caps, requestedEffort);
                if (effort != requestedEffort) {
                    ignored.put("effort", Map.of("requested", requestedEffort.name(), "applied", effort.name(),
                            "reason", "the model does not accept this level; the nearest supported one is used"));
                }
            }
        }
        Double temperature = null;
        if (requestedTemperature != null) {
            if (caps.supportsTemperature()) {
                temperature = requestedTemperature;
            } else {
                ignored.put("temperature", Map.of("requested", requestedTemperature,
                        "reason", "the model does not support temperature"));
            }
        }
        return new Applied(effort, temperature, ignored);
    }

    /** The requested level when supported, else the highest supported level below it, else the lowest above it. */
    private static Effort nearestSupported(ModelCapabilities caps, Effort requested) {
        if (caps.effortLevels().contains(requested)) {
            return requested;
        }
        Effort below = null;
        Effort above = null;
        for (Effort level : Effort.values()) {
            if (!caps.effortLevels().contains(level)) {
                continue;
            }
            if (level.ordinal() < requested.ordinal()) {
                below = level;
            } else if (above == null) {
                above = level;
            }
        }
        return below != null ? below : above;
    }
}
