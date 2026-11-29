package com.personallibrary.conversation;

import java.util.List;
import java.util.UUID;

import io.swagger.v3.oas.annotations.media.Schema;

/**
 * What an answer reports while it is made, in the order it happens: {@code message} (the ids), {@code status} (the phase
 * that starts), {@code passages}, {@code delta} (text as it is written), {@code citation} (one per valid marker),
 * {@code done} or {@code error}. The HTTP endpoint sends each as a server-sent event named {@link #name()} with the
 * record as JSON.
 */
public sealed interface AnswerEvent {

    /** The name of the server-sent event. */
    String name();

    /** The ids of the question and its answer; always the first event. */
    record Started(UUID conversationId, UUID questionId, UUID answerId, UUID traceId) implements AnswerEvent {
        @Override
        public String name() {
            return "message";
        }
    }

    /**
     * The phase that starts: {@code CONDENSING} (a follow-up is turned into a search query), {@code RETRIEVING},
     * {@code GENERATING}, {@code CHECKING}, {@code REPAIRING}.
     */
    record Status(String phase) implements AnswerEvent {
        @Override
        public String name() {
            return "status";
        }
    }

    /** The passages the model is given, labelled {@code P1} to {@code Pn}, and the query they were searched with. */
    record Passages(List<PassageView> passages, AnswerReport report, MessageSnapshot.SearchQuery search)
            implements AnswerEvent {
        public Passages {
            passages = List.copyOf(passages);
        }

        @Override
        public String name() {
            return "passages";
        }
    }

    /** A piece of the answer text, as the model writes it (markers and general-knowledge tags included). */
    record Delta(String text) implements AnswerEvent {
        @Override
        public String name() {
            return "delta";
        }
    }

    /** The citation of the n-th valid marker of the answer. */
    record CitationMade(Citation citation) implements AnswerEvent {
        @Override
        public String name() {
            return "citation";
        }
    }

    /**
     * The answer is complete. {@code content} is its final text (after a repair pass it differs from what was streamed);
     * {@code unsupportedClaims} are the sentences the claim check still doubts.
     */
    record Done(UUID answerId, String content, List<Citation> citations, List<UnsupportedClaim> unsupportedClaims,
            AnswerReport report, Message.Status status) implements AnswerEvent {
        public Done {
            citations = List.copyOf(citations);
            unsupportedClaims = List.copyOf(unsupportedClaims);
        }

        @Override
        public String name() {
            return "done";
        }
    }

    /** The answer could not be made; the message is stored as failed with this code. */
    record Failed(UUID answerId, String code, String message, @Schema(nullable = true) String partial)
            implements AnswerEvent {
        @Override
        public String name() {
            return "error";
        }
    }
}
