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
import com.personallibrary.conversation.internal.CompareService;
import com.personallibrary.conversation.internal.CitationHighlighter;
import com.personallibrary.conversation.internal.ConversationStore;
import com.personallibrary.conversation.internal.ConversationTitler;
import com.personallibrary.conversation.internal.IntentRouter;
import com.personallibrary.conversation.internal.ResearchTools;
import com.personallibrary.conversation.internal.SummaryReader;
import com.personallibrary.conversation.internal.Texts;
import com.personallibrary.processing.SectionService;
import com.personallibrary.system.UserSettingsService;
import com.personallibrary.conversation.internal.ModelSelections;
import com.personallibrary.conversation.internal.ParsedAnswer;
import com.personallibrary.conversation.internal.QueryCondenser;
import com.personallibrary.conversation.internal.QuestionLanguage;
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
 *   <li>a follow-up question is turned into a search query that stands on its own ({@code answer/condense-question});</li>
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
 * {@code FAILED} or {@code CANCELLED} with the text written so far; the question stays. An answer that is stored as
 * complete is final: nothing that happens afterwards (a reader that went away while the last events were sent) changes it.
 * The answers of one conversation are made one at a time ({@code ANSWER_IN_PROGRESS}), whatever branch they are on: the
 * conversation has one active path, and an answer that ends moves it.
 */
@Service
public class AnswerService {

    private static final Logger log = LoggerFactory.getLogger(AnswerService.class);

    /**
     * @param parentId the answer the question follows; null: the conversation's active leaf (or the root of an empty one).
     *                 A question asked after an answer that already has a follow-up is a new branch
     * @param atRoot   the question follows no message: it starts another first question of the conversation (a branch at
     *                 the root). Not together with {@code parentId}
     * @param intent   what the question asks for; null with {@code auto} false: {@code ANSWER}
     * @param settings overrides the conversation's settings for this question only; the conversation keeps its own
     * @param intentInputs what the intent needs besides the question ({@code APPLY}: the problem; {@code TRANSLATE_EXPLAIN}:
     *                 the language, else the owner's setting); null: none
     * @param auto     the owner left the intent on "Auto": it is chosen from the question ({@code intent} is ignored)
     */
    public record Ask(UUID conversationId, UUID parentId, boolean atRoot, String text, Intent intent,
            ConversationSettings settings, IntentInputs intentInputs, boolean auto) {

        public Ask(UUID conversationId, UUID parentId, boolean atRoot, String text, Intent intent,
                ConversationSettings settings) {
            this(conversationId, parentId, atRoot, text, intent, settings, null, false);
        }

        public Ask(UUID conversationId, UUID parentId, String text, Intent intent, ConversationSettings settings) {
            this(conversationId, parentId, false, text, intent, settings, null, false);
        }
    }

    public static final int MAX_QUESTION_CHARS = 20_000;
    /** Rounds of tool calls a {@code RESEARCH} answer may make. */
    public static final int RESEARCH_ROUNDS = 8;

    private final ConversationStore store;
    private final ConversationService conversations;
    private final ScopeResolver scopes;
    private final PassageRetriever retriever;
    private final GenerationGateway generation;
    private final PromptRepository prompts;
    private final ModelSelections models;
    private final AnswerComposer composer;
    private final ExcerptPolicies excerptPolicies;
    private final QueryCondenser condenser;
    private final CitationHighlighter highlighter;
    private final ConversationTitler titler;
    private final IntentRouter router;
    private final SummaryReader summaryReader;
    private final SectionService sectionService;
    private final CompareService compareService;
    private final UserSettingsService userSettings;
    private final TransactionTemplate tx;
    /** Work that follows an answer and must not hold it (the conversation's title). */
    private final java.util.concurrent.ExecutorService background = java.util.concurrent.Executors
            .newVirtualThreadPerTaskExecutor();

    AnswerService(ConversationStore store, ConversationService conversations, ScopeResolver scopes,
            PassageRetriever retriever, GenerationGateway generation, PromptRepository prompts, ModelSelections models,
            AnswerComposer composer, ExcerptPolicies excerptPolicies, QueryCondenser condenser,
            CitationHighlighter highlighter, ConversationTitler titler, IntentRouter router, SummaryReader summaryReader,
            SectionService sectionService, CompareService compareService, UserSettingsService userSettings,
            TransactionTemplate tx) {
        this.compareService = compareService;
        this.titler = titler;
        this.router = router;
        this.summaryReader = summaryReader;
        this.sectionService = sectionService;
        this.userSettings = userSettings;
        this.store = store;
        this.conversations = conversations;
        this.scopes = scopes;
        this.retriever = retriever;
        this.generation = generation;
        this.prompts = prompts;
        this.models = models;
        this.composer = composer;
        this.excerptPolicies = excerptPolicies;
        this.condenser = condenser;
        this.highlighter = highlighter;
        this.tx = tx;
    }

    @jakarta.annotation.PreDestroy
    void close() {
        background.shutdownNow();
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
     * @throws ApiException see {@link #ask}; also {@code ANSWER_IN_PROGRESS} (409) while the conversation is still answering
     *                      and {@code CONVERSATION_SETTINGS_CORRUPT} (500)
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
        return tx.execute(status -> prepare(ask, question));
    }

    /**
     * Makes another answer to the question that {@code answerId} answers, with the settings of that answer changed by
     * {@code override} (what the override leaves out stays as that answer had it, field by field, so the two answers
     * differ only in what the owner changed; the scope cannot change). The new answer is a sibling of the old one under the same question, the old one is kept, and
     * the new one becomes the end of the conversation's active path when it ends. The model sees the same earlier turns
     * the first answer saw: the path to the question, not what came after it.
     *
     * @throws ApiException {@code MESSAGE_NOT_FOUND} (404), {@code MESSAGE_NOT_AN_ANSWER} (400),
     *                      {@code SCOPE_NOT_REGENERABLE} (400), {@code ANSWER_IN_PROGRESS} (409),
     *                      {@code CONVERSATION_SETTINGS_CORRUPT} (500) and the validation errors of the settings
     */
    public Pending regenerate(UUID answerId, RegenerateOverride override) {
        if (override != null && override.scope() != null) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "SCOPE_NOT_REGENERABLE",
                    "An answer cannot be made again from other books: another scope is another question. Ask it as a new "
                            + "question on a branch, or in a new conversation");
        }
        Message target = store.findMessage(answerId).orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND,
                "MESSAGE_NOT_FOUND", "No such message"));
        if (target.role() != Message.Role.ASSISTANT || target.parentId() == null) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "MESSAGE_NOT_AN_ANSWER", "Only an answer can be made again");
        }
        return tx.execute(status -> prepareRegeneration(target, override));
    }

    private Run prepareRegeneration(Message target, RegenerateOverride override) {
        if (!store.lock(target.conversationId())) {
            throw ConversationService.notFound();
        }
        Conversation conversation = conversations.get(target.conversationId());
        refuseWhileAnswering(conversation);
        Message question = store.findMessage(target.parentId()).orElseThrow(() -> new ApiException(
                HttpStatus.NOT_FOUND, "MESSAGE_NOT_FOUND", "The question of this answer is gone"));
        ConversationSettings base = target.snapshot() != null && target.snapshot().settings() != null
                ? target.snapshot().settings() : conversation.settings();
        ConversationSettings settings = conversations.normalise(base.regeneratedWith(override));
        // The intent belongs to the answer: another version of it may have been asked with another intent, and the
        // question keeps the intent it was first asked with.
        Intent intent;
        String source;
        IntentInputs inputs;
        if (override != null && override.intent() != null) {
            intent = override.intent();
            source = "USER";
            inputs = override.intentInputs() != null ? override.intentInputs() : target.intentInputs();
            if (override.intentInputs() == null && target.intent() != intent) {
                inputs = null; // the inputs of another intent do not carry over
            }
        } else {
            intent = target.intent() != null ? target.intent() : question.intent() == null ? Intent.ANSWER
                    : question.intent();
            source = target.intentSource() != null ? target.intentSource() : question.intentSource();
            inputs = target.intentInputs() != null ? target.intentInputs() : question.intentInputs();
        }
        return open(conversation, question.parentId(), question.id(), question.content(), intent, source, inputs, false,
                settings, target.id());
    }

    private void refuseWhileAnswering(Conversation conversation) {
        if (store.hasStreamingAnswer(conversation.id())) {
            throw new ApiException(HttpStatus.CONFLICT, "ANSWER_IN_PROGRESS",
                    "This conversation is still answering the previous question");
        }
    }

    /**
     * Everything that decides what the question is asked with, in one transaction that holds the conversation: the
     * parent, the busy check, the settings and the scope are read after the lock, so two questions cannot follow the same
     * message and a change of settings cannot slip in between. The settings are the conversation's, unless the question
     * follows an answer that was made again with other settings: a branch keeps how it was asked
     * ({@link MessageTree#branchSettings}); the settings of the question itself come over either.
     */
    private Run prepare(Ask ask, String question) {
        if (!store.lock(ask.conversationId())) {
            throw ConversationService.notFound();
        }
        Conversation conversation = conversations.get(ask.conversationId());
        refuseWhileAnswering(conversation);
        UUID parent = parent(conversation, ask);
        ConversationSettings base = new MessageTree(store.messages(conversation.id())).branchSettings(parent)
                .orElse(conversation.settings());
        ConversationSettings settings = conversations.normalise(base.merge(ask.settings()));
        Intent intent = ask.auto() ? null : ask.intent() == null ? Intent.ANSWER : ask.intent();
        return open(conversation, parent, null, question, intent, ask.auto() ? null : "USER", ask.intentInputs(),
                ask.auto(), settings, null);
    }

    /**
     * Stores what the answer needs: the question (unless it exists, as in a regeneration) and an empty answer with the
     * snapshot. {@code parent} is the message the question follows; the earlier turns the model sees are the path to it.
     */
    private Run open(Conversation conversation, UUID parent, UUID existingQuestion, String question, Intent intent,
            String intentSource, IntentInputs inputs, boolean auto, ConversationSettings settings,
            UUID regeneratedFrom) {
        // An intent that is still to be chosen starts with the model of ANSWER; the routing replaces it
        Intent effective = intent == null ? Intent.ANSWER : intent;
        ModelSelections.Applied model = models.apply(settings.model(), effective.promptId());
        RetrievalSettings retrieval = AnswerComposer.retrieval(settings);
        ScopeResolution resolution = scopes.resolve(SourceScope.of(settings.scope()));
        IntentInputs resolvedInputs = intent == null ? null : resolveInputs(intent, inputs, resolution, question);

        UUID questionId = existingQuestion != null ? existingQuestion : UuidV7.generate();
        UUID answerId = UuidV7.generate();
        while (answerId.toString().compareTo(questionId.toString()) <= 0) {
            answerId = UuidV7.generate(); // inside one millisecond the ids need not rise: the answer must follow its question
        }
        UUID trace = UuidV7.generate();
        List<Map<String, Object>> history = composer.history(store.messages(conversation.id()), parent);
        boolean condensing = !history.isEmpty() && retrieval.rewriteQuery();
        MessageSnapshot snapshot = new MessageSnapshot(MessageSnapshot.CURRENT_VERSION, intent, settings.grounding(),
                MessageSnapshot.ScopeSnapshot.of(resolution), model.snapshot(), retrieval.effective(),
                composer.promptVersions(effective, settings, condensing), null, null,
                settings.withRelevanceFilterWrittenOut(), regeneratedFrom, intentSource, resolvedInputs, null, null);
        if (existingQuestion == null) {
            store.insertMessage(questionId, conversation.id(), parent, Message.Role.USER, intent, intentSource,
                    resolvedInputs, question, Message.Status.COMPLETE, null, trace);
        }
        store.insertMessage(answerId, conversation.id(), questionId, Message.Role.ASSISTANT, intent, intentSource,
                resolvedInputs, "", Message.Status.STREAMING, snapshot, trace);
        if (existingQuestion == null) {
            store.asked(conversation.id(), AnswerComposer.titleOf(question));
            // The answer being written is on the path from the start: a reader that opens the conversation meanwhile, or
            // after a restart that interrupted it, finds it there with its state. Another version of an answer is not:
            // it becomes the end of the path when it is complete, so a failed one never hides the answer that was good.
            store.setActiveLeafQuietly(conversation.id(), answerId);
        } else {
            store.touch(conversation.id());
        }
        return new Run(conversation.id(), questionId, answerId, trace, question, effective, auto, intentSource,
                resolvedInputs, settings, retrieval, model, resolution, snapshot, history, existingQuestion == null);
    }

    /**
     * The inputs an intent runs with, checked: {@code APPLY} needs a problem (at most {@value IntentInputs#MAX_PROBLEM_CHARS}
     * characters), {@code TRANSLATE_EXPLAIN} the language (the question's, else the owner's setting, else none: the answer
     * then follows the language of the question), {@code SUMMARIZE} a scope of one book or one section. The other intents
     * need nothing. Returns null when the intent keeps no inputs.
     *
     * @throws ApiException {@code INTENT_INPUT_MISSING}, {@code INTENT_INPUT_TOO_LONG}, {@code INTENT_SCOPE_UNSUPPORTED},
     *                      {@code LANGUAGE_INVALID} (all 400)
     */
    private IntentInputs resolveInputs(Intent intent, IntentInputs inputs, ScopeResolution resolution, String question) {
        if (!intent.fits(resolution.scope().kind())) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INTENT_SCOPE_UNSUPPORTED", intent == Intent.COMPARE
                    ? "A comparison needs several books; this question is asked about " + resolution.scope().kind()
                    : "A summary needs the scope of one book or one section; this question is asked about "
                            + resolution.scope().kind());
        }
        if (intent == Intent.COMPARE && !router.hasSeveralAuthors(resolution)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INTENT_SCOPE_UNSUPPORTED", "A comparison needs books of at "
                    + "least two different authors in the scope; the books of this scope have one");
        }
        switch (intent) {
            case APPLY -> {
                String problem = inputs == null || inputs.problem() == null ? "" : inputs.problem().strip();
                if (problem.isEmpty()) {
                    throw new ApiException(HttpStatus.BAD_REQUEST, "INTENT_INPUT_MISSING",
                            "Applying the books needs the problem it is applied to");
                }
                if (problem.length() > IntentInputs.MAX_PROBLEM_CHARS) {
                    throw new ApiException(HttpStatus.BAD_REQUEST, "INTENT_INPUT_TOO_LONG",
                            "The problem has more than " + IntentInputs.MAX_PROBLEM_CHARS + " characters");
                }
                return new IntentInputs(problem, null);
            }
            case TRANSLATE_EXPLAIN -> {
                String language = UserSettingsService.normaliseLanguage(inputs == null ? null : inputs.language());
                if (language == null) {
                    language = userSettings.get().language();
                }
                return new IntentInputs(null, language);
            }
            default -> {
                return null;
            }
        }
    }

    private UUID parent(Conversation conversation, Ask ask) {
        if (ask.atRoot()) {
            if (ask.parentId() != null) {
                throw new ApiException(HttpStatus.BAD_REQUEST, "PARENT_CONFLICT",
                        "A question is either after an answer (parentId) or at the root (atRoot), not both");
            }
            return null;
        }
        if (ask.parentId() == null) {
            return conversation.activeLeafId();
        }
        Optional<Message> found = store.findMessage(ask.parentId());
        if (found.isEmpty() || !found.get().conversationId().equals(conversation.id())) {
            throw new ApiException(HttpStatus.NOT_FOUND, "PARENT_NOT_FOUND", "No such message in this conversation");
        }
        if (found.get().role() != Message.Role.ASSISTANT) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "PARENT_INVALID", "A question follows an answer");
        }
        return ask.parentId();
    }

    /** One question being answered: its state and the steps. */
    private final class Run implements Pending {
        private final UUID conversationId;
        private final UUID questionId;
        private final UUID answerId;
        private final UUID trace;
        private final String question;
        /** Chosen from the question while the answer runs when {@code auto}. */
        private Intent intent;
        private final boolean auto;
        private String intentSource;
        private IntentInputs inputs;
        /** Whether the question row was stored by this run (a new question), so that a routed intent is written to it too. */
        private final boolean newQuestion;
        private final ConversationSettings settings;
        private final RetrievalSettings retrieval;
        private ModelSelections.Applied model;
        private final ScopeResolution resolution;
        private MessageSnapshot snapshot;
        private final List<Map<String, Object>> history;
        private Consumer<AnswerEvent> events;
        private final StringBuilder written = new StringBuilder();
        private AnswerReport report;
        private UUID generationCallId;

        Run(UUID conversationId, UUID questionId, UUID answerId, UUID trace, String question, Intent intent,
                boolean auto, String intentSource, IntentInputs inputs, ConversationSettings settings,
                RetrievalSettings retrieval, ModelSelections.Applied model, ScopeResolution resolution,
                MessageSnapshot snapshot, List<Map<String, Object>> history, boolean newQuestion) {
            this.auto = auto;
            this.intentSource = intentSource;
            this.inputs = inputs;
            this.newQuestion = newQuestion;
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
            this.report = AnswerReport.started(trace);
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

        /**
         * Chooses the intent of a question asked in Auto ({@code answer/route-intent}), records it on the question and the
         * answer, and gives the answer the model and the prompt versions of that intent. Without a usable scope there is
         * nothing to route on: the question is answered ({@code ANSWER}) and the routing says why.
         */
        private void route() {
            emit(new AnswerEvent.Status("ROUTING"));
            IntentRouter.Routed routed;
            if (resolution.usable()) {
                routed = router.route(question, resolution, context("answer.route", null));
            } else {
                routed = new IntentRouter.Routed(Intent.ANSWER, new MessageSnapshot.Routing(
                        router.options(resolution), null, null, false,
                        "the scope cannot be used, so the question was not routed", null));
            }
            intent = routed.intent();
            intentSource = "ROUTED";
            inputs = resolveInputs(intent, intent == Intent.APPLY ? new IntentInputs(Texts.cut(question,
                    IntentInputs.MAX_PROBLEM_CHARS), null) : null, resolution, question);
            model = models.apply(settings.model(), intent.promptId());
            boolean condensing = !history.isEmpty() && retrieval.rewriteQuery();
            snapshot = snapshot.withIntent(intent, intentSource, model.snapshot(),
                    composer.promptVersions(intent, settings, condensing), inputs, routed.routing());
            tx.executeWithoutResult(s -> {
                store.setIntent(answerId, intent, intentSource, inputs);
                if (newQuestion) {
                    store.setIntent(questionId, intent, intentSource, inputs);
                }
                store.updateSnapshot(answerId, snapshot);
            });
        }

        void execute() {
            if (auto) {
                route();
            }
            GroundingMode mode = settings.grounding();
            List<FoundPassage> found = List.of();
            MessageSnapshot.SearchQuery search = new MessageSnapshot.SearchQuery(question, question,
                    MessageSnapshot.SearchQuery.Source.TYPED, null, null);
            boolean weak = false;
            Map<String, Object> extra = new LinkedHashMap<>();
            if (intent == Intent.RESEARCH) {
                research(mode);
                return;
            }
            if (intent == Intent.COMPARE) {
                compare(mode);
                return;
            }
            if (intent == Intent.SUMMARIZE) {
                emit(new AnswerEvent.Status("RETRIEVING"));
                SummaryReader.Reading reading = summaryReader.read(resolution);
                found = reading.passages();
                extra.put("target", reading.target());
                extra.put("summaries", reading.summaries());
                extra.put("sampled", reading.sampled());
                extra.put("gaps", reading.gaps().stream().map(t -> Map.of("title", t)).toList());
                extra.put("selection", reading.scope() == null ? List.of() : List.of(Map.of("shown",
                        reading.scope().shown(), "total", reading.scope().total())));
                if (reading.scope() != null) {
                    report = report.summarised(reading.scope());
                }
            } else if (!resolution.usable()) {
                emit(new AnswerEvent.Status("RETRIEVING"));
                report = report.scopeUnusable();
                if (mode != GroundingMode.GENERAL) {
                    String problem = resolution.problem() == null ? "The scope cannot be used"
                            : resolution.problem().message();
                    throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "SCOPE_UNUSABLE", problem);
                }
            } else {
                boolean rewrite = retrieval.rewriteQuery();
                if (rewrite && !history.isEmpty()) {
                    emit(new AnswerEvent.Status("CONDENSING"));
                }
                search = condenser.condense(question, rewrite ? history : List.of(), context("answer.condense", null));
                emit(new AnswerEvent.Status("RETRIEVING"));
                String query = intent == Intent.APPLY ? Texts.cut(search.used() + " " + Texts.cut(inputs.problem(), 400),
                        1000) : search.used();
                RetrievalResult result = retriever.retrieve(query, resolution, retrieval,
                        context("answer.retrieve", null));
                found = result.passages();
                weak = weakEvidence(result);
                report = report.searched(result, found.size(), weak);
            }
            if (intent == Intent.TRANSLATE_EXPLAIN) {
                extra.put("language", inputs != null && inputs.language() != null ? inputs.language()
                        : "the language of the question");
            } else if (intent == Intent.APPLY) {
                extra.put("problem", inputs.problem());
            }
            snapshot = snapshot.withSearch(search);
            List<AnswerComposer.Labelled> passages = composer.label(found);
            store.insertPassages(answerId, passages.stream()
                    .map(p -> new ConversationStore.LabelledPassage(p.label(), p.passage())).toList());
            emit(new AnswerEvent.Passages(passages.stream().map(p -> PassageView.of(p.label(), p.passage())).toList(),
                    report, search));

            if (passages.isEmpty() && mode == GroundingMode.STRICT_LIBRARY) {
                complete(AnswerComposer.nothingFound(report), List.of(), List.of(),
                        withSupport(AnswerReport.SupportStatus.SKIPPED, 0, 0, false, 0, null), null);
                return;
            }

            emit(new AnswerEvent.Status("GENERATING"));
            Map<String, Object> variables = composer.variables(question, passages, history, settings.grounding(), weak);
            if (intent != Intent.TRANSLATE_EXPLAIN) {
                variables.put("answerLanguage", QuestionLanguage.directive(QuestionLanguage.detect(question)));
            }
            variables.putAll(extra);
            PromptCall call = new PromptCall(intent.promptId(), variables, model.override(),
                    context("answer.generate", null));
            GenerationResult first = generation.stream(call, delta -> {
                written.append(delta);
                emit(new AnswerEvent.Delta(delta));
            });
            finishGenerated(first, passages, variables, mode);
        }

        /**
         * {@code RESEARCH}: the model calls the tools of {@link ResearchTools} (at most {@value #RESEARCH_ROUNDS} rounds)
         * and writes the answer; the passages the tools returned are the passages of the answer, labelled as they were
         * returned. The text arrives as one piece: a model that uses tools is not streamed.
         */
        private void research(GroundingMode mode) {
            if (!resolution.usable()) {
                throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "SCOPE_UNUSABLE", resolution.problem() == null
                        ? "The scope cannot be used" : resolution.problem().message());
            }
            emit(new AnswerEvent.Status("RESEARCHING"));
            ResearchTools tools = new ResearchTools(resolution, retriever, sectionService, retrieval,
                    context("answer.research.search", null));
            Map<String, Object> variables = new LinkedHashMap<>();
            variables.put("boundary", "b" + UuidV7.generate().toString().replace("-", "").substring(20));
            variables.put("question", question);
            variables.put("grounding", prompts.get(mode.promptId()).body().strip());
            variables.put("answerLanguage", QuestionLanguage.directive(QuestionLanguage.detect(question)));
            variables.put("history", history);
            variables.put("mode", mode.name());
            variables.put("scope", IntentRouter.describe(resolution));
            variables.put("maxRounds", RESEARCH_ROUNDS);
            GenerationResult first = generation.withTools(new PromptCall(intent.promptId(), variables, model.override(),
                    context("answer.generate", null)), tools.tools(), RESEARCH_ROUNDS);
            generationCallId = first.callId();
            List<AnswerComposer.Labelled> passages = tools.passages();
            store.insertPassages(answerId, passages.stream()
                    .map(p -> new ConversationStore.LabelledPassage(p.label(), p.passage())).toList());
            MessageSnapshot.SearchQuery search = new MessageSnapshot.SearchQuery(question, question,
                    MessageSnapshot.SearchQuery.Source.TYPED, tools.calls() + " tool calls, " + tools.refused()
                            + " refused", null);
            snapshot = snapshot.withSearch(search).withResearch(new MessageSnapshot.Research(tools.calls(),
                    tools.refused(), tools.stoppedAtLimit(), ResearchTools.MAX_TOOL_CALLS));
            emit(new AnswerEvent.Passages(passages.stream().map(p -> PassageView.of(p.label(), p.passage())).toList(),
                    report, search));
            if (passages.isEmpty() && mode == GroundingMode.STRICT_LIBRARY) {
                complete(AnswerComposer.nothingFound(report), List.of(), List.of(),
                        withSupport(AnswerReport.SupportStatus.SKIPPED, 0, 0, false, 0, null), null);
                return;
            }
            emit(new AnswerEvent.Status("GENERATING"));
            written.append(first.text());
            emit(new AnswerEvent.Delta(first.text()));
            Map<String, Object> checkVariables = composer.variables(question, passages, history, mode, false);
            finishGenerated(first, passages, checkVariables, mode);
        }

        /**
         * {@code COMPARE}: one search over the scope shared out among the authors, one generation call that returns the
         * structured comparison, its checks, and the text and the citations made from it ({@link CompareService}). The text
         * arrives as one piece, after the checks: the structure is only shown whole.
         */
        private void compare(GroundingMode mode) {
            if (!resolution.usable()) {
                emit(new AnswerEvent.Status("RETRIEVING"));
                report = report.scopeUnusable();
                throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "SCOPE_UNUSABLE", resolution.problem() == null
                        ? "The scope cannot be used" : resolution.problem().message());
            }
            boolean rewrite = retrieval.rewriteQuery();
            if (rewrite && !history.isEmpty()) {
                emit(new AnswerEvent.Status("CONDENSING"));
            }
            MessageSnapshot.SearchQuery search = condenser.condense(question, rewrite ? history : List.of(),
                    context("answer.condense", null));
            emit(new AnswerEvent.Status("RETRIEVING"));
            CompareService.Gathered gathered = compareService.gather(search.used(), resolution, retrieval,
                    context("answer.retrieve", null));
            report = report.searched(gathered.retrieval(), gathered.passages().size(), false);
            snapshot = snapshot.withSearch(search).withRetrieval(gathered.ranWith());
            List<AnswerComposer.Labelled> passages = gathered.passages();
            store.insertPassages(answerId, passages.stream()
                    .map(p -> new ConversationStore.LabelledPassage(p.label(), p.passage())).toList());
            emit(new AnswerEvent.Passages(passages.stream().map(p -> PassageView.of(p.label(), p.passage())).toList(),
                    report, search));
            CompareService.Made made;
            if (passages.isEmpty()) {
                made = compareService.nothingFound(gathered, mode);
            } else {
                made = compareService.compare(gathered, new CompareService.Request(question, history, mode,
                        QuestionLanguage.directive(QuestionLanguage.detect(question)), model.override()),
                        new CompareService.Calls(phase -> emit(new AnswerEvent.Status(phase)),
                                purpose -> context(purpose, null), (purpose, parent) -> context(purpose, parent)));
            }
            generationCallId = made.generated() == null ? null : made.generated().callId();
            written.append(made.answer().text());
            emit(new AnswerEvent.Delta(made.answer().text()));
            complete(made.answer(), made.unsupported(), passages, made.support(), made.generated(), made.comparison());
        }

        /** Parses the generated text, runs the claim check in strict mode and completes the answer. */
        private void finishGenerated(GenerationResult first, List<AnswerComposer.Labelled> passages,
                Map<String, Object> variables, GroundingMode mode) {
            generationCallId = first.callId();
            Map<String, FoundPassage> byLabel = composer.byLabel(passages);
            // a summary does not talk about its own inputs: an opening that does is dropped, so the final text may differ from the stream
            String generated = intent == Intent.SUMMARIZE ? com.personallibrary.shared.SummaryPreamble.strip(first.text()) : first.text();
            ParsedAnswer answer = composer.parse(generated, byLabel.keySet(), mode, intent == Intent.APPLY);
            List<UnsupportedClaim> unsupported = List.of();
            AnswerReport.Support support = null;
            if (mode == GroundingMode.STRICT_LIBRARY) {
                AnswerComposer.Checked checked = checkAndRepair(answer, passages, variables, byLabel);
                answer = checked.answer();
                unsupported = checked.unsupported();
                support = checked.support();
            }
            complete(answer, unsupported, passages, support, first);
        }
        /** The relevance filter ran and kept passages only to keep its minimum: none of them was judged relevant. */
        private boolean weakEvidence(RetrievalResult result) {
            return result.relevance() != null && result.relevance().applied() && !result.passages().isEmpty()
                    && result.passages().stream().allMatch(p -> p.relevance() != null
                            && p.relevance().status() == FoundPassage.RelevanceVerdict.Status.KEPT_ANYWAY);
        }

        /**
         * The claim check, one repair pass when it flags something, and the check of the repaired answer. Whatever goes
         * wrong after the first check leaves the answer as first written with its flags: the text that was paid for is
         * never dropped, and the support status says what could not be done.
         */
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
                        status(checkedFirst), checkedFirst.checked(), 0, false, checkedFirst.unchecked(),
                        checkedFirst.reason(), checkedFirst.applied()));
            }
            emit(new AnswerEvent.Status("REPAIRING"));
            ParsedAnswer repaired;
            UUID repairCall;
            try {
                GenerationResult result = generation.complete(new PromptCall("answer/repair",
                        composer.repairVariables(variables, first, checkedFirst.flagged(), intent), model.override(),
                        context("answer.repair", generationCallId)));
                repairCall = result.callId();
                String repairedText = intent == Intent.SUMMARIZE
                        ? com.personallibrary.shared.SummaryPreamble.strip(result.text()) : result.text();
                repaired = composer.parse(repairedText, byLabel.keySet(), settings.grounding(),
                        intent == Intent.APPLY);
            } catch (ClientDisconnectedException e) {
                throw e;
            } catch (RuntimeException e) {
                log.warn("The repair pass of answer {} failed: {}", answerId, e.getMessage());
                return keepFirst(first, checkedFirst, "The repair pass could not be made (" + describe(e) + ")");
            }
            emit(new AnswerEvent.Status("CHECKING"));
            AnswerComposer.CheckResult checkedSecond;
            try {
                checkedSecond = composer.check(repaired, variables, context("answer.support-check", repairCall));
            } catch (ClientDisconnectedException e) {
                throw e;
            } catch (RuntimeException e) {
                log.warn("The check of the repaired answer {} failed: {}", answerId, e.getMessage());
                return keepFirst(first, checkedFirst, "The repaired answer could not be checked (" + describe(e) + ")");
            }
            if (!checkedSecond.ran()) {
                return keepFirst(first, checkedFirst, "The repaired answer could not be checked ("
                        + checkedSecond.reason() + ")");
            }
            return new AnswerComposer.Checked(repaired, checkedSecond.flagged(), new AnswerReport.Support(
                    status(checkedSecond), checkedSecond.checked(), checkedFirst.flagged().size(), true,
                    checkedSecond.unchecked(), checkedSecond.reason(), checkedSecond.applied()));
        }

        /** The answer as first written, with the sentences the first check flagged. */
        private AnswerComposer.Checked keepFirst(ParsedAnswer first, AnswerComposer.CheckResult checkedFirst,
                String why) {
            return new AnswerComposer.Checked(first, checkedFirst.flagged(), new AnswerReport.Support(
                    AnswerReport.SupportStatus.UNAVAILABLE, checkedFirst.checked(), checkedFirst.flagged().size(), false,
                    checkedFirst.unchecked(), why + "; the answer is kept as first written, with the sentences that were "
                            + "flagged", checkedFirst.applied()));
        }

        private AnswerReport.SupportStatus status(AnswerComposer.CheckResult result) {
            return result.unchecked() > 0 ? AnswerReport.SupportStatus.PARTIAL : AnswerReport.SupportStatus.CHECKED;
        }

        private String describe(RuntimeException e) {
            return e instanceof ApiException api ? api.code() : e.getClass().getSimpleName();
        }

        private AnswerReport.Support withSupport(AnswerReport.SupportStatus status, int checked, int flagged,
                boolean repaired, int unchecked, String reason) {
            return new AnswerReport.Support(status, checked, flagged, repaired, unchecked, reason);
        }

        private void complete(ParsedAnswer answer, List<UnsupportedClaim> unsupported,
                List<AnswerComposer.Labelled> passages, AnswerReport.Support support, GenerationResult generated) {
            complete(answer, unsupported, passages, support, generated, null);
        }

        private void complete(ParsedAnswer answer, List<UnsupportedClaim> unsupported,
                List<AnswerComposer.Labelled> passages, AnswerReport.Support support, GenerationResult generated,
                Comparison comparison) {
            Map<String, FoundPassage> byLabel = composer.byLabel(passages);
            List<Citation> made = composer.citations(answerId, answer, byLabel,
                    excerptPolicies.of(byLabel.values().stream().map(p -> p.book().id()).distinct().toList()));
            List<Citation> citations = withHighlights(made);
            // the items of a comparison cite by rule; the sentences of its text are not judged as prose
            AnswerReport finalReport = report.answered(answer.unknownLabels(), support, comparison != null ? List.of()
                    : AnswerComposer.unsourced(answer, settings.grounding()));
            MessageSnapshot done = generated == null ? snapshot : snapshot.withAnswer(
                    new MessageSnapshot.AnswerSnapshot(generated.callId(), generated.model().vendor(),
                            generated.model().model(), generated.answeringModel(), generated.promptVersion()));
            Boolean stored = tx.execute(status -> {
                if (!store.finishAnswer(answerId, Message.Status.COMPLETE, answer.text(), unsupported, done, finalReport,
                        null, null, comparison)) {
                    return false;
                }
                store.insertCitations(citations);
                store.setActiveLeaf(conversationId, answerId);
                return true;
            });
            if (!Boolean.TRUE.equals(stored)) {
                return;
            }
            // The answer is stored and final. A reader that went away now has missed the end of a complete answer; that
            // changes nothing about it.
            try {
                for (Citation citation : citations) {
                    emit(new AnswerEvent.CitationMade(citation));
                }
                emit(new AnswerEvent.Done(answerId, answer.text(), citations, unsupported, finalReport,
                        Message.Status.COMPLETE));
            } catch (RuntimeException e) {
                log.debug("Answer {} is complete; the reader did not receive all of its last events", answerId);
            }
            // After the events, and not in this thread: the owner already has the answer and the stream ends now. The title
            // is a paid call of its own; however long it takes or however it ends, the answer and the conversation (which
            // is no longer answering) are not affected. An answer without passages (nothing found) names nothing.
            if (!passages.isEmpty()) {
                String text = answer.text();
                background.execute(() -> titler.titleAfterFirstAnswer(conversationId, question, text, trace, answerId));
            }
        }

        /**
         * The rectangles of every citation, computed now so that following a citation later needs only PostgreSQL. A
         * citation whose rectangles cannot be computed now (the PDF cannot be read) is stored without them and gets them
         * when it is read. Never fails the answer.
         */
        private List<Citation> withHighlights(List<Citation> citations) {
            try {
                var results = highlighter.compute(citations.stream()
                        .map(c -> new CitationHighlighter.Item(c, c.anchor())).toList());
                return citations.stream().map(c -> results.containsKey(c.id())
                        ? c.withHighlight(results.get(c.id()).highlight()) : c).toList();
            } catch (RuntimeException e) {
                log.warn("The highlights of answer {} were not computed: {}", answerId, e.getMessage());
                return citations;
            }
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
            if (!finish(Message.Status.FAILED, code, message)) {
                return; // the answer had already ended; there is nothing to report
            }
            try {
                emit(new AnswerEvent.Failed(answerId, code, message, written.isEmpty() ? null : written.toString()));
            } catch (RuntimeException ignored) {
                // the reader is gone as well
            }
        }

        /** Ends the answer that is still being written; false when it had already ended (or could not be stored). */
        private boolean finish(Message.Status status, String code, String message) {
            try {
                Boolean ended = tx.execute(s -> {
                    if (!store.finishAnswer(answerId, status, written.toString(), List.of(), snapshot, report, code,
                            message)) {
                        return false;
                    }
                    return true; // the leaf was set when a new question was stored; a failed regeneration never takes it
                });
                return Boolean.TRUE.equals(ended);
            } catch (RuntimeException e) {
                log.error("Answer {} could not be stored as {}", answerId, status, e);
                return false;
            }
        }
    }
}
