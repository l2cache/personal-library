package com.personallibrary.model;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * One valid revision of a prompt file: the core frontmatter keys shared by every role, the complete frontmatter and
 * the Markdown body.
 *
 * @param id          path of the file below the prompts directory without {@code .md}, for example {@code system/ping}
 * @param version     human-managed {@code version} key, logged with every call
 * @param vendor      vendor requested by the file
 * @param model       model requested by the file
 * @param variables   declared template variables
 * @param frontmatter all frontmatter keys as parsed (numbers, lists and maps keep their YAML types)
 * @param sha256      hash of the file content; every distinct hash is one stored revision
 * @param revisionId  id of the stored {@code prompt_revision}
 * @param origin      {@code file} (prompts directory) or {@code classpath} (packaged fallback)
 */
public record PromptDocument(String id, int version, ModelRole role, String vendor, String model,
        List<String> variables, Map<String, Object> frontmatter, String body, String sha256, UUID revisionId,
        String origin) {
}
