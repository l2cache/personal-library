package com.personallibrary.model;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

/**
 * A stored revision: one distinct content hash of a prompt file.
 *
 * @param firstSeenAt      when this content was first recorded
 * @param lastActivatedAt  when this content last became the active one; going back to older content updates it, so
 *                         the revision with the latest value is the one in use
 */
public record PromptRevision(UUID id, String promptId, int version, String sha256, Map<String, Object> frontmatter,
        String body, Instant firstSeenAt, Instant lastActivatedAt) {
}
