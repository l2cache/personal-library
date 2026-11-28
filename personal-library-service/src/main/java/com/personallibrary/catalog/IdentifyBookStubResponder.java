package com.personallibrary.catalog;

import java.util.Map;

import com.personallibrary.model.StubResponder;

import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/**
 * Offline answer of {@code catalog/identify-book}: the title is the file name without extension, the author is
 * "Stub Author", the language English. Deterministic, so tests and e2e specs can predict the catalog entry.
 */
@Component
class IdentifyBookStubResponder implements StubResponder {

    private final JsonMapper json;

    IdentifyBookStubResponder(JsonMapper json) {
        this.json = json;
    }

    @Override
    public String promptId() {
        return BookIdentifier.PROMPT;
    }

    @Override
    public String respond(Request request) {
        String filename = String.valueOf(request.variables().get("filename"));
        String stem = filename.replaceFirst("(?i)\\.pdf$", "");
        Map<String, Object> answer = new java.util.LinkedHashMap<>();
        answer.put("title", stem);
        answer.put("subtitle", null);
        answer.put("authors", java.util.List.of("Stub Author"));
        answer.put("edition", null);
        answer.put("publisher", "Stub Press");
        answer.put("year", 2020);
        answer.put("isbn", null);
        answer.put("language", "en");
        answer.put("description", "A book identified by the stub model from " + filename + ".");
        return json.writeValueAsString(answer);
    }
}
