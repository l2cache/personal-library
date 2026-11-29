package com.personallibrary.conversation;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;

import com.personallibrary.LibraryFixture;
import com.personallibrary.catalog.IndexingProgress;
import com.personallibrary.model.EmbeddingGateway;
import com.personallibrary.processing.EmbeddingSpaces;
import com.personallibrary.retrieval.RetrievalLibrary;
import com.personallibrary.retrieval.RetrievalSettings;
import com.personallibrary.retrieval.SourceScope;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.ObjectMapper;

/** Seeds books for the conversation tests and asks questions without HTTP, collecting the events. */
final class ConversationFixture {

    final LibraryFixture library;
    final RetrievalLibrary seeder;
    final ConversationService conversations;
    final AnswerService answers;

    ConversationFixture(MockMvc mvc, ObjectMapper json, JdbcTemplate jdbc, EmbeddingGateway embeddings,
            EmbeddingSpaces spaces, IndexingProgress progress, ConversationService conversations,
            AnswerService answers) {
        this.library = new LibraryFixture(mvc, json);
        this.seeder = new RetrievalLibrary(jdbc, embeddings, spaces, progress);
        this.conversations = conversations;
        this.answers = answers;
    }

    /** What an asked question reported and stored. */
    record Asked(Message answer, List<AnswerEvent> events) {

        List<String> names() {
            return events.stream().map(AnswerEvent::name).toList();
        }

        /** The event names with runs of the same name collapsed: {@code message, status, passages, delta, done}. */
        List<String> sequence() {
            List<String> sequence = new ArrayList<>();
            for (String name : names()) {
                if (sequence.isEmpty() || !sequence.get(sequence.size() - 1).equals(name)) {
                    sequence.add(name);
                }
            }
            return sequence;
        }

        <T extends AnswerEvent> List<T> of(Class<T> type) {
            return events.stream().filter(type::isInstance).map(type::cast).toList();
        }

        String streamed() {
            StringBuilder text = new StringBuilder();
            of(AnswerEvent.Delta.class).forEach(d -> text.append(d.text()));
            return text.toString();
        }

        AnswerEvent.Done done() {
            return of(AnswerEvent.Done.class).get(0);
        }
    }

    static ConversationSettings settings(SourceScope scope, GroundingMode mode) {
        return new ConversationSettings(null, scope.document(), mode, null, null, null);
    }

    static ConversationSettings settings(SourceScope scope, GroundingMode mode, ModelSelection model,
            String retrieval, Boolean relevanceFilter) {
        return new ConversationSettings(null, scope.document(), mode, model,
                retrieval == null ? null : RetrievalSettings.fromJson(retrieval), relevanceFilter);
    }

    Conversation conversation(ConversationSettings settings) {
        return conversations.create(null, settings);
    }

    /** Asks in a conversation and runs the answer to its end. */
    Asked ask(UUID conversation, String question) {
        return ask(conversation, question, null, null);
    }

    Asked ask(UUID conversation, String question, ConversationSettings override, Intent intent) {
        List<AnswerEvent> events = new ArrayList<>();
        Consumer<AnswerEvent> sink = events::add;
        Message answer = answers.ask(new AnswerService.Ask(conversation, null, question, intent, override), sink);
        return new Asked(answer, events);
    }

    /** Asks after the given answer (a branch when it already has a follow-up), or at the root. */
    Asked askAfter(UUID conversation, UUID parent, boolean atRoot, String question, ConversationSettings override) {
        List<AnswerEvent> events = new ArrayList<>();
        Message answer = answers.ask(new AnswerService.Ask(conversation, parent, atRoot, question, null, override),
                events::add);
        return new Asked(answer, events);
    }

    /** Makes another answer to the question of {@code answerId}. */
    Asked regenerate(UUID answerId, RegenerateOverride override) {
        List<AnswerEvent> events = new ArrayList<>();
        Message answer = answers.regenerate(answerId, override).run(events::add);
        return new Asked(answer, events);
    }

    /** A regeneration that changes only the retrieval fields of the JSON (a patch: what it leaves out stays). */
    static RegenerateOverride override(String retrievalPatchJson) {
        return new RegenerateOverride(null, null,
                new tools.jackson.databind.json.JsonMapper().readValue(retrievalPatchJson,
                        com.personallibrary.retrieval.RetrievalPatch.class), null, null);
    }

    static RegenerateOverride override(GroundingMode grounding) {
        return new RegenerateOverride(grounding, null, null, null, null);
    }

    static ConversationSettings retrieval(String retrievalJson) {
        return new ConversationSettings(null, null, null, null, RetrievalSettings.fromJson(retrievalJson), null);
    }
}
