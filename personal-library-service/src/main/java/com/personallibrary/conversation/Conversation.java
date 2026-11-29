package com.personallibrary.conversation;

import java.time.Instant;
import java.util.UUID;

import io.swagger.v3.oas.annotations.media.Schema;

/**
 * The root of a conversation: its title, the settings its next question uses and the leaf of the message tree it shows.
 */
public record Conversation(UUID id, @Schema(nullable = true) String title, ConversationSettings settings,
        @Schema(nullable = true) UUID activeLeafId, Instant createdAt, Instant updatedAt) {
}
