package com.personallibrary.model;

import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Validates the role-specific part of a prompt file. The repository checks the core keys of every file; a validator
 * bean checks what only its role uses. A role without a validator is accepted after the core check.
 */
public interface PromptValidator {

    /** The role whose files this validator checks. */
    ModelRole role();

    /** @return one message per problem, empty when the file is valid */
    List<String> problems(Draft draft);

    /**
     * A file under validation.
     *
     * @param resources reads a file below the prompts root by relative path (for example {@code schemas/x.json})
     */
    record Draft(String id, Map<String, Object> frontmatter, String body, List<String> variables,
            ResourceReader resources) {
    }

    @FunctionalInterface
    interface ResourceReader {
        Optional<String> read(String relativePath);
    }
}
