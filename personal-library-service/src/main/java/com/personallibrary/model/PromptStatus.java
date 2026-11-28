package com.personallibrary.model;

/**
 * What the repository knows about one prompt file right now.
 *
 * @param active  the revision in use, null when the file has never been valid and has no packaged fallback
 * @param error   why the current file content is invalid; the {@code active} revision stays in use meanwhile
 * @param warning a remark about a valid revision, for example that its version is lower than one used before
 */
public record PromptStatus(String id, PromptDocument active, String error, String warning) {

    public PromptStatus(String id, PromptDocument active, String error) {
        this(id, active, error, null);
    }

    public boolean valid() {
        return error == null && active != null;
    }
}
