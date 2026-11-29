package com.personallibrary.conversation;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.personallibrary.retrieval.RetrievalSettings;
import com.personallibrary.retrieval.ScopeDocument;
import com.personallibrary.retrieval.SourceScope;
import com.personallibrary.shared.ApiException;

import io.swagger.v3.oas.annotations.media.Schema;
import org.springframework.http.HttpStatus;
import tools.jackson.databind.json.JsonMapper;

/**
 * What a conversation asks its questions with: the source scope, the grounding mode (independent of the scope), the
 * generation model and the retrieval settings. Stored as versioned JSON; every component may be null (the default is
 * the whole library, strict grounding, the prompt's model, default retrieval), so {@code {}} is valid and old stored
 * values stay readable when components are added. A message can carry its own settings; they win for that message and
 * become the conversation's.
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
                override.model != null ? override.model : model,
                override.retrieval != null ? override.retrieval : retrieval,
                override.relevanceFilter != null ? override.relevanceFilter : relevanceFilter);
    }

    /** Whether the relevance filter runs for this grounding mode. */
    public boolean relevanceEnabled() {
        return relevanceFilter != null ? relevanceFilter : grounding == null || grounding == GroundingMode.STRICT_LIBRARY;
    }

    public String toJson() {
        return JSON.writeValueAsString(this);
    }

    /** Never throws: unreadable stored settings read as the defaults. */
    public static ConversationSettings fromJson(String json) {
        try {
            ConversationSettings read = JSON.readValue(json, ConversationSettings.class);
            return read == null ? new ConversationSettings(null, null, null, null, null, null) : read;
        } catch (RuntimeException e) {
            return new ConversationSettings(null, null, null, null, null, null);
        }
    }
}
