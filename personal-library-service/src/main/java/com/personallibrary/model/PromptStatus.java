package com.personallibrary.model;

/**
 * What the repository knows about one prompt file right now.
 *
 * @param active the last valid revision, null when the file has never been valid
 * @param error  why the current file content is invalid; the {@code active} revision stays in use meanwhile
 */
public record PromptStatus(String id, PromptDocument active, String error) {

    public boolean valid() {
        return error == null && active != null;
    }
}
