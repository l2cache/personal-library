package com.personallibrary.conversation;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.personallibrary.retrieval.RetrievalSettings;
import com.personallibrary.retrieval.ScopeDocument;
import com.personallibrary.retrieval.SourceScope;
import com.personallibrary.shared.ApiException;

import io.swagger.v3.oas.annotations.media.Schema;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import tools.jackson.databind.json.JsonMapper;

/**
 * What a conversation asks its questions with: the source scope, the grounding mode (independent of the scope), the
 * generation model and the retrieval settings. Stored as versioned JSON; every component may be null (the default is
 * the whole library, strict grounding, the prompt's model, default retrieval), so {@code {}} is valid and old stored
 * values stay readable when components are added. A message can carry its own settings; they win for that message and
 * belong to that message's snapshot only; the conversation's own settings change through an update of the conversation.
 *
 * @param scope          as the owner chose it; a stored section scope carries its locator ({@code ScopeResolver.anchor})
 * @param relevanceFilter whether the relevance filter drops passages that do not bear on the question; null: on in
 *                       {@code STRICT_LIBRARY}, off otherwise
 * @param retrieval      its {@code relevance} part holds the filter's threshold, vendor and bounds; whether the filter
 *                       runs is {@code relevanceFilter}
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record ConversationSettings(@Schema(nullable = true) Integer version, @Schema(nullable = true) ScopeDocument scope,
        @Schema(nullable = true) GroundingMode grounding, @Schema(nullable = true) ModelSelection model,
        @Schema(nullable = true) RetrievalSettings retrieval, @Schema(nullable = true) Boolean relevanceFilter) {

    public static final int CURRENT_VERSION = 1;
    private static final JsonMapper JSON = JsonMapper.builder().build();

    public ConversationSettings {
        version = version == null ? CURRENT_VERSION : version;
        if (version < 1 || version > CURRENT_VERSION) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "CONVERSATION_SETTINGS_INVALID",
                    "The settings have version " + version + "; this application reads versions 1 to " + CURRENT_VERSION);
        }
    }

    /** The settings with every default written out. */
    public ConversationSettings withDefaults() {
        return new ConversationSettings(version, scope == null ? SourceScope.library().document() : scope,
                grounding == null ? GroundingMode.STRICT_LIBRARY : grounding, model == null ? ModelSelection.DEFAULT : model,
                retrieval == null ? RetrievalSettings.defaults() : retrieval, relevanceFilter);
    }

    /** These settings with every component the {@code override} sets replaced by the override's. */
    public ConversationSettings merge(ConversationSettings override) {
        if (override == null) {
            return this;
        }
        return new ConversationSettings(version, override.scope != null ? override.scope : scope,
                override.grounding != null ? override.grounding : grounding,
                model == null ? override.model : model.merge(override.model),
                override.retrieval != null ? override.retrieval : retrieval,
                override.relevanceFilter != null ? override.relevanceFilter : relevanceFilter);
    }

    /**
     * These settings changed by what an answer is made again with: only what the override names changes. The retrieval
     * settings change field by field (so {@code {"limit": 2}} changes the limit and nothing else), the model part by part,
     * and the scope never.
     */
    public ConversationSettings regeneratedWith(RegenerateOverride override) {
        if (override == null) {
            return this;
        }
        RetrievalSettings base = retrieval == null ? RetrievalSettings.defaults() : retrieval;
        return new ConversationSettings(version, scope, override.grounding() != null ? override.grounding() : grounding,
                model == null ? override.model() : model.merge(override.model()),
                override.retrieval() == null ? retrieval : override.retrieval().applyTo(base),
                override.relevanceFilter() != null ? override.relevanceFilter() : relevanceFilter);
    }

    /**
     * The same settings with the relevance filter written out as a value. A conversation leaves it to the grounding mode (on
     * in {@code STRICT_LIBRARY}); an answer keeps what it was made with, so that making it again in another grounding mode
     * changes the filter only when the owner says so, and a comparison can show it.
     */
    public ConversationSettings withRelevanceFilterWrittenOut() {
        return new ConversationSettings(version, scope, grounding, model, retrieval, relevanceEnabled());
    }

    /** Whether the relevance filter runs for this grounding mode. */
    public boolean relevanceEnabled() {
        return relevanceFilter != null ? relevanceFilter : grounding == null || grounding == GroundingMode.STRICT_LIBRARY;
    }

    public String toJson() {
        return JSON.writeValueAsString(this);
    }

    /**
     * Reads stored settings. A value that cannot be read is an error, never "the defaults": a damaged scope read as the
     * whole library would answer from books the owner did not choose.
     *
     * @throws ApiException {@code CONVERSATION_SETTINGS_CORRUPT} (500)
     */
    public static ConversationSettings fromJson(String json) {
        try {
            ConversationSettings read = JSON.readValue(json, ConversationSettings.class);
            if (read == null) {
                throw new IllegalStateException("the stored settings are empty");
            }
            return read;
        } catch (RuntimeException e) {
            LoggerFactory.getLogger(ConversationSettings.class).error("Stored conversation settings are unreadable", e);
            throw new ApiException(HttpStatus.INTERNAL_SERVER_ERROR, "CONVERSATION_SETTINGS_CORRUPT",
                    "The stored settings of this conversation cannot be read. The conversation can still be deleted.");
        }
    }
}
