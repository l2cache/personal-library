package com.personallibrary.conversation;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.personallibrary.conversation.internal.CitationHighlighter;
import com.personallibrary.conversation.internal.ConversationStore;
import com.personallibrary.conversation.internal.ModelSelections;
import com.personallibrary.retrieval.RetrievalSettings;
import com.personallibrary.retrieval.ScopeResolver;
import com.personallibrary.retrieval.SourceScope;
import com.personallibrary.shared.ApiException;
import com.personallibrary.shared.UuidV7;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Conversations: create, list, read and change their title and settings. Settings are checked when they are stored (the
 * scope is anchored to the current section tree, the model is checked against the catalog), so a conversation never holds
 * settings that a question could not be asked with.
 */
@Service
public class ConversationService {

    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(ConversationService.class);

    public static final int MAX_TITLE = 200;
    private static final int LIST_LIMIT = 200;

    private final ConversationStore store;
    private final ScopeResolver scopes;
    private final ModelSelections models;
    private final CitationHighlighter highlighter;
    private final TransactionTemplate tx;

    ConversationService(ConversationStore store, ScopeResolver scopes, ModelSelections models,
            CitationHighlighter highlighter, TransactionTemplate tx) {
        this.tx = tx;
        this.store = store;
        this.highlighter = highlighter;
        this.scopes = scopes;
        this.models = models;
    }

    /** @param settings null or partial: what it leaves out is the default */
    public Conversation create(String title, ConversationSettings settings) {
        ConversationSettings normal = normalise(settings == null ? new ConversationSettings(null, null, null, null,
                null, null) : settings);
        UUID id = UuidV7.generate();
        store.insertConversation(id, cleanTitle(title), normal);
        return get(id);
    }

    /**
     * The conversations, at most 200 ({@code more}: there are others the list does not show).
     *
     * @param search null or blank: all; else those with this text in the title or in a question or answer of any branch
     * @param order  null: last used first
     */
    public Listing list(String search, ConversationStore.Order order) {
        List<ConversationStore.Summary> found = store.list(LIST_LIMIT + 1, search,
                order == null ? ConversationStore.Order.RECENT : order);
        return found.size() > LIST_LIMIT ? new Listing(found.subList(0, LIST_LIMIT), true) : new Listing(found, false);
    }

    /** @param more whether more conversations match than the {@value #LIST_LIMIT} listed */
    public record Listing(List<ConversationStore.Summary> items, boolean more) {
    }

    /**
     * Makes the path through {@code messageId} the one the conversation shows: the active leaf becomes the leaf that path
     * ends in ({@link MessageTree#leafUnder}). Refused while an answer is being written, because that answer moves the
     * leaf when it ends.
     *
     * @throws ApiException {@code CONVERSATION_NOT_FOUND}, {@code MESSAGE_NOT_FOUND} (404), {@code ANSWER_IN_PROGRESS} (409)
     */
    public Conversation selectPath(UUID conversationId, UUID messageId) {
        return tx.execute(status -> {
            if (!store.lock(conversationId)) {
                throw notFound();
            }
            if (store.hasStreamingAnswer(conversationId)) {
                throw new ApiException(HttpStatus.CONFLICT, "ANSWER_IN_PROGRESS",
                        "This conversation is still answering; its path cannot be changed now");
            }
            MessageTree tree = new MessageTree(store.messages(conversationId));
            if (tree.find(messageId).isEmpty()) {
                throw new ApiException(HttpStatus.NOT_FOUND, "MESSAGE_NOT_FOUND", "No such message in this conversation");
            }
            store.setActiveLeafQuietly(conversationId, tree.leafUnder(messageId));
            return get(conversationId);
        });
    }

    /** @throws ApiException {@code CONVERSATION_NOT_FOUND} (404) */
    public Conversation get(UUID id) {
        return store.findConversation(id).orElseThrow(ConversationService::notFound);
    }

    public ConversationDetail detail(UUID id) {
        Conversation conversation = get(id);
        List<Message> messages = store.messages(id);
        List<UUID> ids = messages.stream().map(Message::id).toList();
        Map<UUID, List<Citation>> citations = store.citations(ids);
        Map<UUID, List<PassageView>> passages = store.passageViews(ids);
        return new ConversationDetail(conversation, messages.stream().map(m -> new ConversationDetail.MessageView(m,
                citations.getOrDefault(m.id(), List.of()), passages.getOrDefault(m.id(), List.of()))).toList());
    }

    /** Renames and/or changes the settings of the next questions; null leaves a part as it is. */
    public Conversation update(UUID id, String title, ConversationSettings settings) {
        Conversation current = get(id);
        ConversationSettings merged = settings == null ? null : normalise(current.settings().merge(settings));
        store.update(id, title == null ? null : cleanTitle(title), merged);
        return get(id);
    }

    public void delete(UUID id) {
        if (!store.deleteConversation(id)) {
            throw notFound();
        }
    }

    /**
     * Settings with every default written out and every part checked: the scope is read and anchored, the model is looked
     * up in the catalog, the retrieval settings were validated when they were read.
     *
     * @throws ApiException {@code SCOPE_INVALID}, {@code MODEL_SELECTION_INVALID}, {@code MODEL_NOT_IN_CATALOG},
     *                      {@code TEMPERATURE_INVALID} (400)
     */
    public ConversationSettings normalise(ConversationSettings settings) {
        ConversationSettings full = settings.withDefaults();
        models.validate(full.model());
        SourceScope scope = scopes.anchor(SourceScope.of(full.scope()));
        RetrievalSettings retrieval = full.retrieval();
        return new ConversationSettings(full.version(), scope.document(), full.grounding(), full.model(), retrieval,
                full.relevanceFilter());
    }

    /** The defaults a conversation falls back on, as the running application has them. */
    public ConversationDefaults defaults() {
        List<ConversationDefaults.GroundingDefault> groundings = java.util.Arrays.stream(GroundingMode.values())
                .map(m -> new ConversationDefaults.GroundingDefault(m, new ConversationSettings(null, null, m, null, null,
                        null).relevanceEnabled())).toList();
        List<ConversationDefaults.IntentModel> intents = java.util.Arrays.stream(Intent.values()).map(i -> {
            ModelSelections.PromptModel model = models.promptModel(i.promptId());
            return new ConversationDefaults.IntentModel(i, model.vendor(), model.model());
        }).toList();
        return new ConversationDefaults(GroundingMode.STRICT_LIBRARY, groundings, intents);
    }

    /**
     * A citation. One made without rectangles (before they were computed when an answer completes), or whose span could
     * not be located in an older text of the book, gets them now, from the book's PDF (materialised from PostgreSQL
     * when the cache lacks it), and they are stored: this is the backfill, done on the first read.
     *
     * @throws ApiException {@code CITATION_NOT_FOUND} (404)
     */
    public Citation citation(UUID id) {
        Citation citation = store.findCitation(id).orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND,
                "CITATION_NOT_FOUND", "No such citation"));
        try {
            if (!highlighter.stale(citation)) {
                return citation;
            }
            var computed = highlighter.compute(citation, store.anchor(id).orElse(null));
            if (computed.isEmpty()) {
                return citation;
            }
            CitationHighlighter.Result result = computed.get();
            if (!store.updateHighlight(id, result.highlight(), result.fix())) {
                return store.findCitation(id).orElse(citation); // a newer result was stored meanwhile
            }
            Citation updated = citation.withHighlight(result.highlight());
            CitationHighlighter.SpanFix fix = result.fix();
            return fix == null ? updated : updated.withSpan(fix.charStart(), fix.charEnd(), fix.pdfPage(),
                    fix.pdfPageEnd(), fix.printedPage(), fix.printedPageEnd());
        } catch (RuntimeException e) {
            // reading a citation never fails because its highlight could not be worked out: it is returned as stored
            log.warn("The highlight of citation {} could not be completed: {}", id, e.toString());
            return citation;
        }
    }

    static ApiException notFound() {
        return new ApiException(HttpStatus.NOT_FOUND, "CONVERSATION_NOT_FOUND", "No such conversation");
    }

    private static String cleanTitle(String title) {
        if (title == null || title.isBlank()) {
            return null;
        }
        String clean = title.strip().replaceAll("\\s+", " ");
        return com.personallibrary.conversation.internal.Texts.cut(clean, MAX_TITLE);
    }
}
