package com.personallibrary.conversation.internal;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.personallibrary.conversation.MessageSnapshot.SearchQuery;
import com.personallibrary.model.CallContext;
import com.personallibrary.model.GenerationGateway;
import com.personallibrary.model.GenerationResult;
import com.personallibrary.model.PromptCall;
import com.personallibrary.shared.UuidV7;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Turns a follow-up question into a search query that stands on its own: "and what about the second one?" means nothing to
 * a search, "what does the second book say about aggregate roots?" does. One generation call
 * ({@code answer/condense-question}) from the earlier turns and the question. The first question of a conversation is
 * searched as typed and costs no call; when the call fails, the typed question is searched and the snapshot says so.
 */
@Component
public class QueryCondenser {

    public static final String PROMPT = "answer/condense-question";
    static final int MAX_QUERY_CHARS = 500;

    private static final Logger log = LoggerFactory.getLogger(QueryCondenser.class);

    private final GenerationGateway generation;

    QueryCondenser(GenerationGateway generation) {
        this.generation = generation;
    }

    /** @param history the earlier turns on the path to the question, oldest first; empty for a first question */
    public SearchQuery condense(String question, List<Map<String, Object>> history, CallContext context) {
        if (history.isEmpty()) {
            return new SearchQuery(question, question, SearchQuery.Source.TYPED, null, null);
        }
        Map<String, Object> variables = new LinkedHashMap<>();
        variables.put("boundary", "b" + UuidV7.generate().toString().replace("-", "").substring(20));
        variables.put("question", question);
        variables.put("history", history);
        try {
            GenerationResult result = generation.complete(PromptCall.of(PROMPT, variables, context));
            String query = clean(result.text());
            if (query.isEmpty()) {
                return fallback(question, "the model returned no query", result.callId());
            }
            return new SearchQuery(question, query, SearchQuery.Source.CONDENSED, null, result.callId());
        } catch (RuntimeException e) {
            log.warn("The follow-up question could not be condensed, it is searched as typed: {}", e.getMessage());
            return fallback(question, e instanceof com.personallibrary.shared.ApiException api ? api.code()
                    : "INTERNAL_ERROR", null);
        }
    }

    private static SearchQuery fallback(String question, String reason, java.util.UUID callId) {
        return new SearchQuery(question, question, SearchQuery.Source.FALLBACK, reason, callId);
    }

    /** One line, no quotation marks around it, white space collapsed, at most {@value #MAX_QUERY_CHARS} characters. */
    static String clean(String raw) {
        if (raw == null) {
            return "";
        }
        String line = raw.lines().map(String::strip).filter(l -> !l.isEmpty()).findFirst().orElse("");
        line = line.replaceAll("^[\"'`“‘]+|[\"'`”’]+$", "").replaceAll("\\s+", " ").strip();
        return Texts.cut(line, MAX_QUERY_CHARS).strip();
    }
}
