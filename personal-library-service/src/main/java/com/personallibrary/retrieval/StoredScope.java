package com.personallibrary.retrieval;

import com.personallibrary.shared.ApiException;

/**
 * A scope as it is stored: the JSON text and the {@link SourceScope} it reads as, if this version can read it. Loading
 * never fails, so one row written by a newer version cannot break the others; {@code problem} says why a scope is
 * unreadable. {@link ScopeResolver#resolve(StoredScope)} turns an unreadable scope into "cannot be used", never into
 * the whole library.
 */
public record StoredScope(String json, SourceScope scope, String problem) {

    public static StoredScope of(SourceScope scope) {
        return new StoredScope(scope.toJson(), scope, null);
    }

    /** Never throws. */
    public static StoredScope read(String json) {
        try {
            return new StoredScope(json, SourceScope.fromJson(json), null);
        } catch (ApiException e) {
            return new StoredScope(json, null, e.getMessage());
        }
    }

    public boolean readable() {
        return scope != null;
    }
}
