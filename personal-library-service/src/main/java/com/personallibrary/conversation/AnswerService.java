package com.personallibrary.conversation;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Consumer;

import com.personallibrary.catalog.ExcerptPolicies;
import com.personallibrary.conversation.internal.AnswerComposer;
import com.personallibrary.conversation.internal.ConversationStore;
import com.personallibrary.conversation.internal.ModelSelections;
import com.personallibrary.conversation.internal.ParsedAnswer;
import com.personallibrary.model.CallContext;
import com.personallibrary.model.GenerationGateway;
import com.personallibrary.model.GenerationResult;
import com.personallibrary.model.PromptCall;
import com.personallibrary.model.PromptRepository;
import com.personallibrary.retrieval.FoundPassage;
import com.personallibrary.retrieval.PassageRetriever;
import com.personallibrary.retrieval.RetrievalResult;
import com.personallibrary.retrieval.RetrievalSettings;
import com.personallibrary.retrieval.ScopeResolution;
import com.personallibrary.retrieval.ScopeResolver;
import com.personallibrary.retrieval.SourceScope;
import com.personallibrary.shared.ApiException;
import com.personallibrary.shared.UuidV7;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Answers a question in a conversation, step by step, reporting each step as an {@link AnswerEvent}:
 *
 * <ol>
 *   <li>the settings of the question (the conversation's, overridden by the question's) are checked, the scope is resolved
 *       now, and the question and its (still empty) answer are stored with a snapshot of all of it;</li>
 *   <li>the passages are retrieved in the scope, filtered for relevance when the settings say so (strict grounding by
 *       default), and labelled {@code P1} to {@code Pn};</li>
 *   <li>the answer is generated and streamed ({@code answer/answer} or {@code answer/explain} with the grounding block of
 *       its mode);</li>
 *   <li>strict grounding: the sentences are put to the claim check; flagged sentences get one repair pass and the answer is
 *       checked again; what is still flagged is stored as unsupported;</li>
 *   <li>the valid markers become citations, and the message is completed.</li>
 * </ol>
 *
 * No database transaction is open while a model is called. A failure or a reader that went away ends the answer as
 * {@code FAILED} or {@code CANCELLED} with the text written so far; the question stays.
 */
@Service
public class AnswerService {

    private static final Logger log = LoggerFactory.getLogger(AnswerService.class);

    /**
     * @param parentId the message the question follows; null: the conversation's active leaf (or the root of an empty one)
     * @param intent   null: {@code ANSWER}
     * @param settings overrides the conversation's settings for this question and is kept as the conversation's
     */
    public record Ask(UUID conversationId, UUID parentId, String text, Intent intent, ConversationSettings settings) {
    }

    public static final int MAX_QUESTION_CHARS = 20_000;

    private final ConversationStore store;
    private final ConversationService conversations;
    private final ScopeResolver scopes;
    private final PassageRetriever retriever;
    private final GenerationGateway generation;
    private final PromptRepository prompts;
    private final ModelSelections models;
    private final AnswerComposer composer;
    private final ExcerptPolicies excerptPolicies;
    private final TransactionTemplate tx;

    AnswerService(ConversationStore store, ConversationService conversations, ScopeResolver scopes,
            PassageRetriever retriever, GenerationGateway generation, PromptRepository prompts, ModelSelections models,
            AnswerComposer composer, ExcerptPolicies excerptPolicies, TransactionTemplate tx) {
        this.store = store;
        this.conversations = conversations;
        this.scopes = scopes;
        this.retriever = retriever;
        this.generation = generation;
        this.prompts = prompts;
        this.models = models;
        this.composer = composer;
        this.excerptPolicies = excerptPolicies;
        this.tx = tx;
    }

    /**
     * Asks the question and runs the answer to its end, reporting to {@code events}. Returns the stored answer message.
     *
     * @throws ApiException before anything is stored: {@code CONVERSATION_NOT_FOUND}, {@code QUESTION_EMPTY},
     *                      {@code QUESTION_TOO_LONG}, {@code PARENT_NOT_FOUND}, and the validation errors of the settings
     */
    public Message ask(Ask ask, Consumer<AnswerEvent> events) {
        return start(ask).run(events);
    }

    /** A question that is stored and waits to be answered: {@link #run} makes the answer. */
    public interface Pending {
        UUID conversationId();

        UUID questionId();

        UUID answerId();

        /** Answers the question, reporting to {@code events}; returns the stored answer message. Call once. */
        Message run(Consumer<AnswerEvent> events);
    }

    /**
     * Checks the question and its settings, stores the question and an empty answer, and returns what is needed to make
     * the answer. Everything that can be refused is refused here, before any model is called, so an HTTP endpoint can
     * answer a malformed request with a plain error.
     *
     * @throws ApiException see {@link #ask}
     */
    public Pending start(Ask ask) {
        String question = ask.text() == null ? "" : ask.text().strip();
        if (question.isEmpty()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "QUESTION_EMPTY", "The question is empty");
        }
        if (question.length() > MAX_QUESTION_CHARS) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "QUESTION_TOO_LONG",
                    "The question has more than " + MAX_QUESTION_CHARS + " characters");
        }
        Conversation conversation = conversations.get(ask.conversationId());
        UUID parent = parent(conversation, ask.parentId());
        ConversationSettings settings = ask.settings() == null ? conversation.settings()
                : conversation.settings().merge(ask.settings());
        settings = conversations.normalise(settings);
        Intent intent = ask.intent() == null ? Intent.ANSWER : ask.intent();
        ModelSelections.Applied model = models.apply(settings.model(), intent.promptId());
        RetrievalSettings retrieval = AnswerComposer.retrieval(settings);
        ScopeResolution resolution = scopes.resolve(SourceScope.of(settings.scope()));

        UUID questionId = UuidV7.generate();
        UUID answerId = UuidV7.generate();
        UUID trace = UuidV7.generate();
        MessageSnapshot snapshot = new MessageSnapshot(MessageSnapshot.CURRENT_VERSION, intent, settings.grounding(),
                MessageSnapshot.ScopeSnapshot.of(resolution), model.snapshot(), retrieval.effective(),
                composer.promptVersions(intent, settings), null);
        List<Map<String, Object>> history = composer.history(store.messages(conversation.id()), parent);
        ConversationSettings kept = settings;
        tx.executeWithoutResult(status -> {
            store.insertMessage(questionId, conversation.id(), parent, Message.Role.USER, intent, "USER", question,
                    Message.Status.COMPLETE, null, trace);
            store.insertMessage(answerId, conversation.id(), questionId, Message.Role.ASSISTANT, null, null, "",
                    Message.Status.STREAMING, snapshot, trace);
            store.asked(conversation.id(), kept, AnswerComposer.titleOf(question));
        });

        Run run = new Run(conversation.id(), questionId, answerId, trace, question, intent, settings, retrieval, model,
                resolution, snapshot, history);
        return run;
    }

    private UUID parent(Conversation conversation, UUID requested) {
        if (requested == null) {
            return conversation.activeLeafId();
        }
        Optional<Message> found = store.findMessage(requested);
        if (found.isEmpty() || !found.get().conversationId().equals(conversation.id())) {
            throw new ApiException(HttpStatus.NOT_FOUND, "PARENT_NOT_FOUND", "No such message in this conversation");
        }
        return requested;
    }

    /** One question being answered: its state and the steps. */
    private final class Run implements Pending {
        private final UUID conversationId;
        private final UUID questionId;
        private final UUID answerId;
        private final UUID trace;
        private final String question;
        private final Intent intent;
        private final ConversationSettings settings;
        private final RetrievalSettings retrieval;
        private final ModelSelections.Applied model;
        private final ScopeResolution resolution;
        private final MessageSnapshot snapshot;
        private final List<Map<String, Object>> history;
        private Consumer<AnswerEvent> events;
        private final StringBuilder written = new StringBuilder();
        private AnswerReport report;
        private UUID generationCallId;

        Run(UUID conversationId, UUID questionId, UUID answerId, UUID trace, String question, Intent intent,
                ConversationSettings settings, RetrievalSettings retrieval, ModelSelections.Applied model,
                ScopeResolution resolution, MessageSnapshot snapshot, List<Map<String, Object>> history) {
            this.conversationId = conversationId;
            this.questionId = questionId;
            this.answerId = answerId;
            this.trace = trace;
            this.question = question;
            this.intent = intent;
            this.settings = settings;
            this.retrieval = retrieval;
            this.model = model;
            this.resolution = resolution;
            this.snapshot = snapshot;
            this.history = history;
            this.report = new AnswerReport(null, List.of(), List.of(), 0, null, 0, List.of(), null, trace);
        }

        @Override
        public UUID conversationId() {
            return conversationId;
        }

        @Override
        public UUID questionId() {
            return questionId;
        }

        @Override
        public UUID answerId() {
            return answerId;
        }

        @Override
        public Message run(Consumer<AnswerEvent> sink) {
            this.events = sink;
            try {
                emit(new AnswerEvent.Started(conversationId, questionId, answerId, trace));
                execute();
            } catch (ClientDisconnectedException e) {
                cancel();
            } catch (RuntimeException e) {
                fail(e);
            }
            return store.findMessage(answerId).orElseThrow();
        }

        void emit(AnswerEvent event) {
            events.accept(event);
        }

        private CallContext context(String purpose, UUID parentCall) {
            return new CallContext(trace, purpose, null, conversationId, answerId, parentCall);
        }

        void execute() {
            GroundingMode mode = settings.grounding();
            emit(new AnswerEvent.Status("RETRIEVING"));
            List<FoundPassage> found = List.of();
            if (!resolution.usable()) {
                report = new AnswerReport(RetrievalResult.Outcome.SCOPE_UNUSABLE, List.of(), List.of(), 0, null, 0,
                        List.of(), null, trace);
                if (mode != GroundingMode.GENERAL) {
                    String problem = resolution.problem() == null ? "The scope cannot be used"
                            : resolution.problem().message();
                    throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "SCOPE_UNUSABLE", problem);
                }
            } else {
                RetrievalResult result = retriever.retrieve(question, resolution, retrieval,
                        context("answer.retrieve", null));
                found = result.passages();
                report = new AnswerReport(result.outcome(), result.notes(), result.booksWithoutEvidence(),
                        result.dropped().size(), result.relevance(), found.size(), List.of(), null,
                        result.stats().traceId());
            }
            List<AnswerComposer.Labelled> passages = composer.label(found);
            store.insertPassages(answerId, passages.stream()
                    .map(p -> new ConversationStore.LabelledPassage(p.label(), p.passage())).toList());
            emit(new AnswerEvent.Passages(passages.stream().map(p -> PassageView.of(p.label(), p.passage())).toList(),
                    report));

            if (passages.isEmpty() && mode == GroundingMode.STRICT_LIBRARY) {
                complete(AnswerComposer.nothingFound(report), List.of(), List.of(),
                        withSupport(AnswerReport.SupportStatus.SKIPPED, 0, 0, false, 0, null), null);
                return;
            }

            emit(new AnswerEvent.Status("GENERATING"));
            Map<String, Object> variables = composer.variables(question, passages, history, settings.grounding());
            PromptCall call = new PromptCall(intent.promptId(), variables, model.override(),
                    context("answer.generate", null));
            GenerationResult first = generation.stream(call, delta -> {
                written.append(delta);
                emit(new AnswerEvent.Delta(delta));
            });
            generationCallId = first.callId();
            Map<String, FoundPassage> byLabel = composer.byLabel(passages);
            ParsedAnswer answer = composer.parse(first.text(), byLabel.keySet(), mode);
            List<UnsupportedClaim> unsupported = List.of();
            AnswerReport.Support support = null;
            if (mode == GroundingMode.STRICT_LIBRARY) {
                AnswerComposer.Checked checked = checkAndRepair(answer, passages, variables, byLabel);
                answer = checked.answer();
                unsupported = checked.unsupported();
                support = checked.support();
            }
            report = new AnswerReport(report.outcome(), report.notes(), report.booksWithoutEvidence(),
                    report.droppedPassages(), report.relevance(), report.passageCount(), answer.unknownLabels(), support,
                    report.searchTraceId());
            complete(answer, unsupported, passages, support, first);
        }

        /** The claim check, one repair pass when it flags something, and the check of the repaired answer. */
        private AnswerComposer.Checked checkAndRepair(ParsedAnswer first, List<AnswerComposer.Labelled> passages,
                Map<String, Object> variables, Map<String, FoundPassage> byLabel) {
            emit(new AnswerEvent.Status("CHECKING"));
            var checkedFirst = composer.check(first, variables, context("answer.support-check", generationCallId));
            if (!checkedFirst.ran()) {
                return new AnswerComposer.Checked(first, List.of(), new AnswerReport.Support(
                        AnswerReport.SupportStatus.UNAVAILABLE, 0, 0, false, 0, checkedFirst.reason()));
            }
            if (checkedFirst.flagged().isEmpty()) {
                return new AnswerComposer.Checked(first, List.of(), new AnswerReport.Support(
                        AnswerReport.SupportStatus.CHECKED, checkedFirst.checked(), 0, false, checkedFirst.unchecked(),
                        null));
            }
            emit(new AnswerEvent.Status("REPAIRING"));
            ParsedAnswer repaired;
            UUID repairCall;
            try {
                GenerationResult result = generation.complete(new PromptCall("answer/repair",
                        composer.repairVariables(variables, first, checkedFirst.flagged()), model.override(),
                        context("answer.repair", generationCallId)));
                repairCall = result.callId();
                repaired = composer.parse(result.text(), byLabel.keySet(), settings.grounding());
            } catch (com.personallibrary.model.ModelException e) {
                log.warn("The repair pass of answer {} failed: {}", answerId, e.getMessage());
                return new AnswerComposer.Checked(first, checkedFirst.flagged(), new AnswerReport.Support(
                        AnswerReport.SupportStatus.CHECKED, checkedFirst.checked(), checkedFirst.flagged().size(), false,
                        checkedFirst.unchecked(), "The repair pass failed: " + e.code()));
            }
            emit(new AnswerEvent.Status("CHECKING"));
            var checkedSecond = composer.check(repaired, variables, context("answer.support-check", repairCall));
            List<UnsupportedClaim> surviving;
            if (checkedSecond.ran()) {
                surviving = checkedSecond.flagged();
            } else {
                // the repaired answer could not be checked: what is known is that these sentences are still in it
                surviving = checkedFirst.flagged().stream().filter(c -> repaired.text().contains(c.sentence())).toList();
            }
            return new AnswerComposer.Checked(repaired, surviving, new AnswerReport.Support(
                    checkedSecond.ran() ? AnswerReport.SupportStatus.CHECKED : AnswerReport.SupportStatus.UNAVAILABLE,
                    checkedSecond.checked(), checkedFirst.flagged().size(), true, checkedSecond.unchecked(),
                    checkedSecond.reason()));
        }

        private AnswerReport.Support withSupport(AnswerReport.SupportStatus status, int checked, int flagged,
                boolean repaired, int unchecked, String reason) {
            return new AnswerReport.Support(status, checked, flagged, repaired, unchecked, reason);
        }

        private void complete(ParsedAnswer answer, List<UnsupportedClaim> unsupported,
                List<AnswerComposer.Labelled> passages, AnswerReport.Support support, GenerationResult generated) {
            Map<String, FoundPassage> byLabel = composer.byLabel(passages);
            List<Citation> citations = composer.citations(answerId, answer, byLabel,
                    excerptPolicies.of(byLabel.values().stream().map(p -> p.book().id()).distinct().toList()));
            AnswerReport finalReport = new AnswerReport(report.outcome(), report.notes(), report.booksWithoutEvidence(),
                    report.droppedPassages(), report.relevance(), report.passageCount(), answer.unknownLabels(),
                    support, report.searchTraceId());
            MessageSnapshot done = generated == null ? snapshot : snapshot.withAnswer(
                    new MessageSnapshot.AnswerSnapshot(generated.callId(), generated.model().vendor(),
                            generated.model().model(), generated.answeringModel(), generated.promptVersion()));
            tx.executeWithoutResult(status -> {
                store.insertCitations(citations);
                store.finishAnswer(answerId, Message.Status.COMPLETE, answer.text(), unsupported, done, finalReport,
                        null, null);
                store.setActiveLeaf(conversationId, answerId);
            });
            for (Citation citation : citations) {
                emit(new AnswerEvent.CitationMade(citation));
            }
            emit(new AnswerEvent.Done(answerId, answer.text(), citations, unsupported, finalReport,
                    Message.Status.COMPLETE));
        }

        void cancel() {
            finish(Message.Status.CANCELLED, "CANCELLED", "The reader went away before the answer was complete");
        }

        void fail(RuntimeException e) {
            String code = e instanceof ApiException api ? api.code() : "INTERNAL_ERROR";
            String message = e instanceof ApiException ? e.getMessage() : "The answer could not be made";
            if (!(e instanceof ApiException)) {
                log.error("Answer {} failed", answerId, e);
            } else {
                log.warn("Answer {} failed: {} {}", answerId, code, e.getMessage());
            }
            finish(Message.Status.FAILED, code, message);
            try {
                emit(new AnswerEvent.Failed(answerId, code, message, written.isEmpty() ? null : written.toString()));
            } catch (RuntimeException ignored) {
                // the reader is gone as well
            }
        }

        private void finish(Message.Status status, String code, String message) {
            try {
                tx.executeWithoutResult(s -> {
                    store.finishAnswer(answerId, status, written.toString(), List.of(), snapshot, report, code, message);
                    store.setActiveLeaf(conversationId, answerId);
                });
            } catch (RuntimeException e) {
                log.error("Answer {} could not be stored as {}", answerId, status, e);
            }
        }
    }
}
