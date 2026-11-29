package com.personallibrary.conversation;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.personallibrary.retrieval.RetrievalSettings;
import com.personallibrary.retrieval.ScopeDocument;
import com.personallibrary.retrieval.ScopeResolution;

import io.swagger.v3.oas.annotations.media.Schema;

/**
 * What an answer was made with, frozen when the question was asked: the scope as the books it consulted at that moment
 * (a collection or the library is not a list of books later), the grounding mode, the model with what was asked of it
 * and what it ignored, the retrieval settings that really ran, and the versions of the prompt files. Changing the
 * conversation's settings afterwards never changes a snapshot.
 *
 * @param search the query the passages were searched with, next to the question as typed; null before the search is
 *               made
 * @param answer who answered; filled when the generation finished, null before and when it failed
 * @param settings the settings the question was asked with (the conversation's merged with the question's override,
 *               normalised, the relevance filter written out as a value), exactly as they were given to the answer; a
 *               regeneration starts from them (and changes only what it names, retrieval field by field), and so do the
 *               questions that follow an answer that was made again. Null in answers stored before it was kept.
 * @param regeneratedFrom the answer this one is another version of (a regeneration of the same question); null for an
 *               answer to a question as first asked
 * @param intentSource {@code USER} (the owner chose the intent) or {@code ROUTED} (the intent was chosen from the question);
 *               null in answers stored before intents were chosen
 * @param intentInputs what the intent was given besides the question (the problem, the language used)
 * @param routing how the intent was chosen, when it was; null when the owner chose it
 * @param research what a {@code RESEARCH} answer did with its tools; null for every other intent
 */
public record MessageSnapshot(int version, Intent intent, GroundingMode grounding, ScopeSnapshot scope,
        ModelSnapshot model, RetrievalSettings retrieval, Map<String, Integer> promptVersions,
        @Schema(nullable = true) SearchQuery search, @Schema(nullable = true) AnswerSnapshot answer,
        @Schema(nullable = true) ConversationSettings settings, @Schema(nullable = true) UUID regeneratedFrom,
        @Schema(nullable = true) String intentSource, @Schema(nullable = true) IntentInputs intentInputs,
        @Schema(nullable = true) Routing routing, @Schema(nullable = true) Research research) {

    public static final int CURRENT_VERSION = 1;

    public MessageSnapshot {
        promptVersions = Map.copyOf(promptVersions);
    }

    public MessageSnapshot withAnswer(AnswerSnapshot answer) {
        return new MessageSnapshot(version, intent, grounding, scope, model, retrieval, promptVersions, search, answer,
                settings, regeneratedFrom, intentSource, intentInputs, routing, research);
    }

    /** The snapshot with the retrieval settings that really ran (a comparison shares the places out among authors). */
    public MessageSnapshot withRetrieval(RetrievalSettings retrieval) {
        return new MessageSnapshot(version, intent, grounding, scope, model, retrieval, promptVersions, search, answer,
                settings, regeneratedFrom, intentSource, intentInputs, routing, research);
    }

    public MessageSnapshot withSearch(SearchQuery search) {
        return new MessageSnapshot(version, intent, grounding, scope, model, retrieval, promptVersions, search, answer,
                settings, regeneratedFrom, intentSource, intentInputs, routing, research);
    }

    public MessageSnapshot withResearch(Research research) {
        return new MessageSnapshot(version, intent, grounding, scope, model, retrieval, promptVersions, search, answer,
                settings, regeneratedFrom, intentSource, intentInputs, routing, research);
    }

    /** The snapshot of an answer whose intent was chosen from the question: the intent, its model and prompts follow. */
    public MessageSnapshot withIntent(Intent intent, String intentSource, ModelSnapshot model,
            Map<String, Integer> promptVersions, IntentInputs intentInputs, Routing routing) {
        return new MessageSnapshot(version, intent, grounding, scope, model, retrieval,
                promptVersions, search, answer, settings, regeneratedFrom, intentSource, intentInputs, routing, research);
    }

    /**
     * How an intent was chosen from the question ({@code intent: Auto}): which intents were on offer, what the decision
     * chose and how sure it was.
     *
     * @param options     the intents the scope allowed
     * @param chosen      the intent the decision preferred; null when it gave no usable answer
     * @param probability its confidence; null when it gave no answer
     * @param accepted    the confidence reached the decision file's threshold, so {@code chosen} was used; otherwise
     *                    {@code ANSWER} was
     * @param problem     why the decision gave no answer (a vendor failure); null otherwise
     * @param callId      the {@code llm_call} row of the decision
     */
    public record Routing(List<Intent> options, @Schema(nullable = true) Intent chosen,
            @Schema(nullable = true) Double probability, boolean accepted, @Schema(nullable = true) String problem,
            @Schema(nullable = true) UUID callId) {
        public Routing {
            options = List.copyOf(options);
        }
    }

    /**
     * What a research answer did with its tools.
     *
     * @param toolCalls      calls that were handled, those refused as malformed or out of scope included
     * @param refused        calls that were refused (outside the scope, malformed, or beyond the call budget)
     * @param stoppedAtLimit a budget ran out (the tool calls, the passages that can be labelled or the text that can be
     *                       shown): the answer may rest on less than the model would have read
     * @param callBudget     the tool-call budget of one answer
     */
    public record Research(int toolCalls, int refused, boolean stoppedAtLimit, int callBudget) {
    }

    /**
     * The search query of a question. The first question of a conversation is searched as typed; a follow-up is turned
     * into a query that stands on its own by one generation call ({@code answer/condense-question}).
     *
     * @param typed  the question as the owner wrote it
     * @param used   the query the passages were searched with
     * @param source how {@code used} came about
     * @param reason why the typed question was used although a standalone query was wanted ({@code FALLBACK}); else null
     * @param callId the {@code llm_call} row that condensed the question; null when none was made
     */
    public record SearchQuery(String typed, String used, Source source, @Schema(nullable = true) String reason,
            @Schema(nullable = true) UUID callId) {

        public enum Source {
            /** No earlier turn on the path: the question stands alone. */
            TYPED,
            /** A follow-up, condensed into a standalone query. */
            CONDENSED,
            /** A follow-up whose condensing failed: the typed question was used. */
            FALLBACK
        }
    }

    /**
     * The scope of the question as it was resolved: the scope that was stored (a section with its locator), what it meant
     * then (books consulted, books left out and why, the section span) and the embedding space searched.
     */
    public record ScopeSnapshot(@Schema(nullable = true) ScopeDocument scope, String spaceKey, Instant resolvedAt,
            boolean usable, @Schema(nullable = true) ScopeResolution.Problem problem,
            List<ScopeResolution.ConsultedBook> books, int bookCount, List<ScopeResolution.Exclusion> excluded,
            int excludedCount, @Schema(nullable = true) ScopeResolution.SectionSpan section,
            @Schema(nullable = true) ScopeResolution.CollectionInfo collection) {

        public ScopeSnapshot {
            books = List.copyOf(books);
            excluded = List.copyOf(excluded);
        }

        public static ScopeSnapshot of(ScopeResolution r) {
            return new ScopeSnapshot(r.scope() == null ? null : r.scope().document(), r.spaceKey(), r.resolvedAt(),
                    r.usable(), r.problem(), r.books(), r.bookCount(), r.excluded(), r.excludedCount(), r.section(),
                    r.collection());
        }
    }

    /**
     * The model selection of the message. {@code vendor} and {@code model} are what was asked (the prompt file's own when
     * the selection named none); {@code effort} and {@code temperature} are what was asked and what the model accepts is
     * {@code effortApplied} / {@code temperatureApplied}; everything that was asked and not applied is in
     * {@code ignored} (for example the temperature of a model that does not support it).
     *
     * @param willAnswer vendor and model that answer after substitution, null when no vendor could be resolved
     */
    public record ModelSnapshot(String vendor, String model, @Schema(nullable = true) String effort,
            @Schema(nullable = true) Double temperature, @Schema(nullable = true) String effortApplied,
            @Schema(nullable = true) Double temperatureApplied, Map<String, Object> ignored,
            @Schema(nullable = true) String willAnswer) {

        public ModelSnapshot {
            ignored = Map.copyOf(ignored);
        }
    }

    /** @param callId the {@code llm_call} row of the generation; @param answeringModel the id the vendor reports */
    public record AnswerSnapshot(@Schema(nullable = true) UUID callId, String vendor, String model,
            @Schema(nullable = true) String answeringModel, int promptVersion) {
    }
}
