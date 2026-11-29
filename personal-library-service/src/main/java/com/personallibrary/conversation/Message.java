package com.personallibrary.conversation;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import io.swagger.v3.oas.annotations.media.Schema;

/**
 * A node of a conversation tree. A question is a {@code USER} message; its answer is an {@code ASSISTANT} message whose
 * parent it is.
 *
 * @param content      the question, or the answer as stored: Markdown with {@code [P3]} markers of valid passages and
 *                     {@code <gk>} spans of general knowledge
 * @param snapshot     what the message was made with: the scope as the books it consulted, grounding, model, retrieval
 *                     and prompt versions (assistant messages)
 * @param report       what the retrieval and the claim check reported (assistant messages)
 * @param errorCode    why the message is {@code FAILED} or {@code CANCELLED}
 * @param intentInputs the intent-specific inputs the message was made with (the problem of an {@code APPLY}, the language
 *                     of an explanation); null when the intent needs none
 * @param comparison   the structured result of a {@code COMPARE} answer, which belongs to this version of the answer; null
 *                     for every other message, and when the stored document cannot be read ({@code comparisonProblem})
 * @param comparisonProblem {@code UNREADABLE} when a comparison is stored for the message but this version cannot read it
 *                     (the text of the answer is still there); null otherwise
 */
public record Message(UUID id, UUID conversationId, @Schema(nullable = true) UUID parentId, Role role,
        @Schema(nullable = true) Intent intent, @Schema(nullable = true) String intentSource, String content,
        List<UnsupportedClaim> unsupportedClaims, @Schema(nullable = true) MessageSnapshot snapshot,
        @Schema(nullable = true) AnswerReport report, Status status, @Schema(nullable = true) String errorCode,
        @Schema(nullable = true) String errorMessage, @Schema(nullable = true) UUID traceId, Instant createdAt,
        @Schema(nullable = true) Instant completedAt, @Schema(nullable = true) IntentInputs intentInputs,
        @Schema(nullable = true) Comparison comparison, @Schema(nullable = true) String comparisonProblem) {

    /** {@code comparisonProblem} of a stored comparison that cannot be read. */
    public static final String COMPARISON_UNREADABLE = "UNREADABLE";

    public enum Role { USER, ASSISTANT }

    /** {@code STREAMING}: being written; {@code COMPLETE}; {@code FAILED}; {@code CANCELLED}: the reader went away. */
    public enum Status { STREAMING, COMPLETE, FAILED, CANCELLED }

    public Message {
        unsupportedClaims = List.copyOf(unsupportedClaims);
    }
}
