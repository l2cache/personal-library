package com.personallibrary.model;

/**
 * The outcome of vendor/model resolution: what was requested and what will actually answer.
 *
 * @param source             where the request came from: {@code override}, {@code role-switch} or {@code prompt}
 * @param substitutionReason why the effective vendor differs from the requested one, null when it does not
 */
public record ResolvedModel(String vendorRequested, String modelRequested, String vendor, String model,
        String source, String substitutionReason) {

    public boolean substituted() {
        return substitutionReason != null;
    }
}
