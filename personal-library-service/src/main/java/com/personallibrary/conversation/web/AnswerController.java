package com.personallibrary.conversation.web;

import java.io.IOException;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

import com.personallibrary.conversation.AnswerEvent;
import com.personallibrary.conversation.AnswerService;
import com.personallibrary.conversation.ClientDisconnectedException;
import com.personallibrary.conversation.ConversationSettings;
import com.personallibrary.conversation.RegenerateOverride;
import com.personallibrary.conversation.Intent;
import com.personallibrary.conversation.IntentInputs;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import tools.jackson.databind.json.JsonMapper;

/** Asking a question: the answer arrives as server-sent events. */
@RestController
class AnswerController {

    private static final Logger log = LoggerFactory.getLogger(AnswerController.class);
    /** An answer with a repair pass and several decisions can take a few minutes. */
    private static final long TIMEOUT_MS = 10 * 60 * 1000L;

    /**
     * @param parentId the answer the question follows; null: the conversation's active leaf. A question after an answer
     *                 that already has a follow-up is a new branch
     * @param atRoot   true: the question follows no message (another first question); not together with parentId
     * @param intent   what the question asks for; null: {@code ANSWER} (unless {@code auto}); see {@code Intent}
     * @param intentInputs what the intent needs besides the question: {@code problem} for {@code APPLY} (required),
     *                 {@code language} for {@code TRANSLATE_EXPLAIN} (else the owner's setting)
     * @param auto     true: the intent is chosen from the question (the answer reports which and how sure); {@code intent}
     *                 is ignored
     * @param settings overrides the settings this question is asked with, for this question only (its snapshot records
     *                 them; the conversation keeps its own, which change through the update of the conversation). Those
     *                 are the conversation's, or, after an answer that was made again with other settings, that answer's:
     *                 scope,
     *                 grounding, model (vendor, model, effort, temperature; a part left out stays as the conversation
     *                 has it), retrieval
     */
    public record AskBody(@Schema(nullable = true) UUID parentId, @Schema(nullable = true) Boolean atRoot, String text,
            @Schema(nullable = true) Intent intent, @Schema(nullable = true) ConversationSettings settings,
            @Schema(nullable = true) IntentInputs intentInputs, @Schema(nullable = true) Boolean auto) {
    }

    /**
     * @param settings what the new answer is made with, over the settings of the answer it is made again from: only what
     *                 is named changes (retrieval field by field, model, effort, temperature, grounding, relevance
     *                 filter); the scope never does
     */
    public record RegenerateBody(@Schema(nullable = true) RegenerateOverride settings) {
    }

    /**
     * The payloads of the events of the stream, for the generated client: {@code message}, {@code status},
     * {@code passages}, {@code delta}, {@code citation}, {@code done} and {@code error} carry the matching member.
     */
    public record AnswerStream(AnswerEvent.Started message, AnswerEvent.Status status, AnswerEvent.Passages passages,
            AnswerEvent.Delta delta, AnswerEvent.CitationMade citation, AnswerEvent.Done done,
            AnswerEvent.Failed error) {
    }

    private final AnswerService answers;
    private final JsonMapper json;
    private final ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();
    private final ScheduledExecutorService keepAlive = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread thread = new Thread(r, "answer-keep-alive");
        thread.setDaemon(true);
        return thread;
    });
    private final long keepAliveMs;

    AnswerController(AnswerService answers, JsonMapper json,
            @Value("${pl.conversation.keep-alive-ms:15000}") long keepAliveMs) {
        this.answers = answers;
        this.json = json;
        this.keepAliveMs = keepAliveMs;
    }

    @PreDestroy
    void close() {
        executor.shutdownNow();
        keepAlive.shutdownNow();
    }

    @Operation(summary = "Asks a question and streams the answer",
            description = "The question and an empty answer are stored first; a malformed request is refused with an"
                    + " ordinary error (404 CONVERSATION_NOT_FOUND, PARENT_NOT_FOUND; 400 QUESTION_EMPTY,"
                    + " QUESTION_TOO_LONG and the settings errors of the conversation). Then the response is a stream of"
                    + " events named message (the ids), status (RETRIEVING, GENERATING, CHECKING, REPAIRING), passages,"
                    + " delta (text as it is written), citation (one per valid marker), and done or error. Comment frames"
                    + " (:keep-alive) are sent now and then while nothing else is. 409 ANSWER_IN_PROGRESS while the"
                    + " conversation is still answering. A failure"
                    + " after the stream started is the error event; the message is then stored as FAILED. Closing the"
                    + " connection cancels the answer.")
    @ApiResponse(responseCode = "200", content = @Content(mediaType = MediaType.TEXT_EVENT_STREAM_VALUE,
            schema = @Schema(implementation = AnswerStream.class)))
    @PostMapping(path = "/api/conversations/{id}/messages", consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    SseEmitter ask(@PathVariable UUID id, @RequestBody AskBody body) {
        return stream(answers.start(new AnswerService.Ask(id, body.parentId(), Boolean.TRUE.equals(body.atRoot()),
                body.text(), body.intent(), body.settings(), body.intentInputs(), Boolean.TRUE.equals(body.auto()))));
    }

    @Operation(summary = "Makes another answer to the question an answer belongs to, and streams it",
            description = "The new answer is a sibling of the given one under the same question; the given one is kept."
                    + " It starts from the settings that answer was made with, changed by the settings of the body, and"
                    + " the model sees the turns before the question only. It becomes the end of the conversation's"
                    + " active path when it is complete (a failed or cancelled one does not: the answer that was good stays). The stream is that of asking a question. 404 MESSAGE_NOT_FOUND, 400"
                    + " MESSAGE_NOT_AN_ANSWER, SCOPE_NOT_REGENERABLE (a scope in the body: another scope is another question), 409"
                    + " ANSWER_IN_PROGRESS and the settings errors.")
    @ApiResponse(responseCode = "200", content = @Content(mediaType = MediaType.TEXT_EVENT_STREAM_VALUE,
            schema = @Schema(implementation = AnswerStream.class)))
    @PostMapping(path = "/api/messages/{id}/regenerate", consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    SseEmitter regenerate(@PathVariable UUID id, @RequestBody RegenerateBody body) {
        return stream(answers.regenerate(id, body.settings()));
    }

    private SseEmitter stream(AnswerService.Pending pending) {
        SseEmitter emitter = new SseEmitter(TIMEOUT_MS);
        executor.execute(() -> {
            // A comment frame now and then, so that a proxy does not drop the connection during the phases that send
            // nothing (the claim check and the repair pass take a while).
            ScheduledFuture<?> beat = keepAlive.scheduleAtFixedRate(() -> comment(emitter), keepAliveMs, keepAliveMs,
                    TimeUnit.MILLISECONDS);
            try {
                pending.run(event -> send(emitter, event));
                emitter.complete();
            } catch (RuntimeException e) {
                log.warn("The answer {} ended abnormally", pending.answerId(), e);
                emitter.completeWithError(e);
            } finally {
                beat.cancel(false);
            }
        });
        return emitter;
    }

    private void send(SseEmitter emitter, AnswerEvent event) {
        try {
            synchronized (emitter) {
                emitter.send(SseEmitter.event().name(event.name()).data(json.writeValueAsString(event),
                        MediaType.TEXT_PLAIN));
            }
        } catch (IOException | IllegalStateException e) {
            throw new ClientDisconnectedException(e);
        }
    }

    private void comment(SseEmitter emitter) {
        try {
            synchronized (emitter) {
                emitter.send(SseEmitter.event().comment("keep-alive"));
            }
        } catch (IOException | IllegalStateException e) {
            // the reader is gone: the next event notices and cancels the answer
        }
    }
}
