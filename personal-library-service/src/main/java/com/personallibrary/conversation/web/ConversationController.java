package com.personallibrary.conversation.web;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import com.personallibrary.conversation.Citation;
import com.personallibrary.conversation.Conversation;
import com.personallibrary.conversation.ConversationDefaults;
import com.personallibrary.conversation.ConversationDetail;
import com.personallibrary.conversation.ConversationService;
import com.personallibrary.conversation.ConversationSettings;
import com.personallibrary.conversation.internal.ConversationStore;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Schema;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** Conversations: list, create, read, change; and the citations their answers made. */
@RestController
class ConversationController {

    /** @param questions how many questions were asked; @param grounding, scopeKind of the conversation's settings */
    public record ConversationListItem(UUID id, @Schema(nullable = true) String title, Instant createdAt,
            Instant updatedAt, int questions, @Schema(nullable = true) String grounding,
            @Schema(nullable = true) String scopeKind, @Schema(nullable = true) String lastQuestion,
            @Schema(nullable = true) String snippet) {
    }

    /** The order of the list. */
    public enum ListOrder { RECENT, CREATED, TITLE }

    /** @param messageId any message of the conversation: the path through it becomes the active one */
    public record SelectPath(UUID messageId) {
    }

    public record ConversationList(List<ConversationListItem> items) {
    }

    /** @param settings missing parts are the defaults: the whole library, strict grounding, the prompt's model */
    public record CreateConversation(@Schema(nullable = true) String title,
            @Schema(nullable = true) ConversationSettings settings) {
    }

    /**
     * Parts that are null stay as they are; settings given are merged over the current ones, part by part (a model
     * selection that names only an effort keeps the vendor and model; {@code model: {}} resets it to the prompt's own).
     */
    public record UpdateConversation(@Schema(nullable = true) String title,
            @Schema(nullable = true) ConversationSettings settings) {
    }

    private final ConversationService conversations;

    ConversationController(ConversationService conversations) {
        this.conversations = conversations;
    }

    @Operation(summary = "The conversations, most recently used first unless another order is asked for",
            description = "At most 200, with the number of questions (of every branch), the grounding mode, the scope"
                    + " kind and the newest question. `q` keeps the conversations that have that text in their title or"
                    + " in any question or answer of any branch, and `snippet` is the first message that holds it."
                    + " `order`: RECENT (last used first, the default), CREATED (newest first), TITLE (A to Z).")
    @GetMapping(path = "/api/conversations", produces = MediaType.APPLICATION_JSON_VALUE)
    ConversationList list(@RequestParam(required = false) String q, @RequestParam(required = false) ListOrder order) {
        ConversationStore.Order sort = order == null ? null : ConversationStore.Order.valueOf(order.name());
        return new ConversationList(conversations.list(q, sort).stream().map(s -> new ConversationListItem(s.id(),
                s.title(), s.createdAt(), s.updatedAt(), s.questions(), s.grounding(), s.scopeKind(), s.lastQuestion(),
                snippet(s.snippet(), q))).toList());
    }

    /** The part of the matching message around the searched text. */
    private static String snippet(String message, String q) {
        if (message == null || q == null || q.isBlank()) {
            return null;
        }
        String flat = message.replaceAll("\\s+", " ");
        int at = flat.toLowerCase(java.util.Locale.ROOT).indexOf(q.strip().toLowerCase(java.util.Locale.ROOT));
        int from = Math.max(0, at < 0 ? 0 : at - 60);
        int to = Math.min(flat.length(), from + 200);
        return (from > 0 ? "…" : "") + flat.substring(from, to) + (to < flat.length() ? "…" : "");
    }

    @Operation(summary = "What a conversation does when its settings leave something out",
            description = "The grounding mode, whether the relevance filter runs in each mode, and the model each intent"
                    + " answers with (the model of its prompt file).")
    @GetMapping(path = "/api/conversation-defaults", produces = MediaType.APPLICATION_JSON_VALUE)
    ConversationDefaults defaults() {
        return conversations.defaults();
    }

    @Operation(summary = "Starts a conversation",
            description = "Settings are checked: 400 SCOPE_INVALID, MODEL_SELECTION_INVALID, MODEL_NOT_IN_CATALOG,"
                    + " TEMPERATURE_INVALID, RETRIEVAL_SETTINGS_INVALID. A scope that cannot be used right now is"
                    + " accepted; asking says why it cannot be used.")
    @PostMapping(path = "/api/conversations", consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    @ResponseStatus(HttpStatus.CREATED)
    Conversation create(@RequestBody CreateConversation body) {
        return conversations.create(body.title(), body.settings());
    }

    @Operation(summary = "A conversation with every message of its tree",
            description = "Oldest message first; each message has its citations and the passages it was given (without"
                    + " their text). 404 CONVERSATION_NOT_FOUND.")
    @GetMapping(path = "/api/conversations/{id}", produces = MediaType.APPLICATION_JSON_VALUE)
    ConversationDetail get(@PathVariable UUID id) {
        return conversations.detail(id);
    }

    @Operation(summary = "Renames a conversation or changes the settings its next question uses")
    @PatchMapping(path = "/api/conversations/{id}", consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    Conversation update(@PathVariable UUID id, @RequestBody UpdateConversation body) {
        return conversations.update(id, body.title(), body.settings());
    }

    @Operation(summary = "Shows another path of the message tree",
            description = "The active leaf becomes the leaf the path through the given message ends in: the message itself"
                    + " when nothing follows it, else the newest follower at every fork below it. Choosing a sibling"
                    + " branch therefore brings back where that branch last ended. Returns the conversation with its"
                    + " new active leaf. 404 CONVERSATION_NOT_FOUND, MESSAGE_NOT_FOUND; 409 ANSWER_IN_PROGRESS.")
    @PutMapping(path = "/api/conversations/{id}/active-leaf", consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    Conversation selectPath(@PathVariable UUID id, @RequestBody SelectPath body) {
        return conversations.selectPath(id, body.messageId());
    }

    @Operation(summary = "Deletes a conversation with its messages and citations")
    @DeleteMapping("/api/conversations/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void delete(@PathVariable UUID id) {
        conversations.delete(id);
    }

    @Operation(summary = "A citation with the place it points at",
            description = "Everything is a snapshot taken when the answer was made: it resolves after the book was"
                    + " processed again and without the cache. {@code readerPath} opens the book at the cited page."
                    + " 404 CITATION_NOT_FOUND.")
    @GetMapping(path = "/api/citations/{id}", produces = MediaType.APPLICATION_JSON_VALUE)
    Citation citation(@PathVariable UUID id) {
        return conversations.citation(id);
    }
}
