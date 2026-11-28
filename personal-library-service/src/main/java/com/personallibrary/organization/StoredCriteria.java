package com.personallibrary.organization;

import com.personallibrary.catalog.CatalogCriteria;

import tools.jackson.databind.json.JsonMapper;

/**
 * The criteria column of a smart collection as it is stored: the JSON text, and the {@link CatalogCriteria} it reads
 * as, if the current reader can read it. A row written by a newer version, or whose values violate the limits of the
 * current criteria, is kept as it is with {@code criteria} null and {@code problem} saying why: loading it never fails,
 * so one unreadable row cannot break the other collections. Replacing the criteria is the way out.
 *
 * @param json     the stored JSON, exactly as read (or as written for new criteria)
 * @param criteria the readable criteria, null when unreadable
 * @param problem  why the stored JSON cannot be read, null when readable
 */
public record StoredCriteria(String json, CatalogCriteria criteria, String problem) {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    public static StoredCriteria of(CatalogCriteria criteria) {
        return new StoredCriteria(JSON.writeValueAsString(criteria), criteria, null);
    }

    /** Never throws: unreadable JSON yields a value with a {@code problem}. */
    public static StoredCriteria read(String json) {
        try {
            CatalogCriteria criteria = JSON.readValue(json, CatalogCriteria.class);
            if (criteria == null) {
                return new StoredCriteria(json, null, "The stored criteria are empty");
            }
            return new StoredCriteria(json, criteria, null);
        } catch (RuntimeException e) {
            Throwable cause = e;
            while (cause.getCause() != null && !(cause instanceof com.personallibrary.shared.ApiException)) {
                cause = cause.getCause();
            }
            return new StoredCriteria(json, null, cause.getMessage() == null ? "The stored criteria cannot be read"
                    : cause.getMessage());
        }
    }

    public boolean readable() {
        return criteria != null;
    }
}
