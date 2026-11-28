package com.personallibrary.model;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

/** A stored revision: one distinct content hash of a prompt file. */
public record PromptRevision(UUID id, String promptId, int version, String sha256, Map<String, Object> frontmatter,
        String body, Instant firstSeenAt) {
}
