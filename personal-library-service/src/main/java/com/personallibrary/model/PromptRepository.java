package com.personallibrary.model;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * The prompt files. Every method reads the files again, so an edit takes effect on the next call without restart.
 * An edit that fails validation keeps the last valid revision active and is reported by {@link #status}.
 */
public interface PromptRepository {

    /**
     * The active revision of a prompt.
     *
     * @throws ModelException {@code PROMPT_NOT_FOUND}, or {@code PROMPT_INVALID} when the file was never valid
     */
    PromptDocument get(String id);

    PromptStatus status(String id);

    /** All prompt files of the prompts directory and the packaged fallback, valid or not. */
    List<PromptStatus> list();

    /** A file below the prompts root, for example a schema referenced by {@code output-schema}. */
    Optional<String> resource(String relativePath);

    /** Stored revisions of a prompt, newest first. */
    List<PromptRevision> revisions(String promptId);

    Optional<PromptRevision> revision(UUID id);
}
