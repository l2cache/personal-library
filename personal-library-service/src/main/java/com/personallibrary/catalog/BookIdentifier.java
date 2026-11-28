package com.personallibrary.catalog;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.personallibrary.catalog.LocalExtraction.PdfProperties;
import com.personallibrary.model.CallContext;
import com.personallibrary.model.GenerationGateway;
import com.personallibrary.model.GenerationResult;
import com.personallibrary.model.PromptCall;

import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Asks the model (prompt {@code catalog/identify-book}) who wrote the book and what it is called, from the file name,
 * the PDF properties and the text of the first and last pages. The call is logged with purpose
 * {@value #PURPOSE}.
 */
@Component
class BookIdentifier {

    static final String PURPOSE = "IDENTIFY_BOOK";
    static final String PROMPT = "catalog/identify-book";

    private final GenerationGateway generation;
    private final JsonMapper json;

    BookIdentifier(GenerationGateway generation, JsonMapper json) {
        this.generation = generation;
        this.json = json;
    }

    /**
     * @param supplied what the owner supplied; given to the model as fixed facts
     * @throws com.personallibrary.model.ModelException when the call fails; the upload then fails with it
     */
    IdentificationCandidate identify(UUID bookId, String filename, int pageCount, LocalExtraction local,
            IdentificationCandidate supplied) {
        PdfProperties props = local.properties();
        Map<String, Object> variables = new LinkedHashMap<>();
        variables.put("filename", filename);
        variables.put("pageCount", pageCount);
        variables.put("pdfTitle", nullToEmpty(props.title()));
        variables.put("pdfAuthor", nullToEmpty(props.author()));
        variables.put("pdfSubject", nullToEmpty(props.subject()));
        variables.put("hasText", local.hasTextLayer());
        variables.put("firstPages", local.firstPagesText());
        variables.put("lastPages", local.lastPagesText());
        variables.put("suppliedTitle", supplied.title() == null ? "(not supplied)" : supplied.title());
        variables.put("suppliedAuthors",
                supplied.authors().isEmpty() ? "(not supplied)" : String.join("; ", supplied.authors()));

        GenerationResult result = generation.complete(PromptCall.of(PROMPT, variables,
                CallContext.of(PURPOSE).forBook(bookId)));
        return parse(result.structuredJson());
    }

    IdentificationCandidate parse(String structuredJson) {
        JsonNode root = json.readTree(structuredJson);
        List<String> authors = new ArrayList<>();
        JsonNode names = root.path("authors");
        if (names.isArray()) {
            names.forEach(n -> authors.add(n.asString()));
        }
        JsonNode year = root.path("year");
        return new IdentificationCandidate(text(root, "title"), authors, text(root, "subtitle"),
                text(root, "edition"), text(root, "publisher"), year.isInt() ? year.intValue() : null,
                text(root, "isbn"), text(root, "language"), text(root, "description"));
    }

    private static String text(JsonNode root, String field) {
        JsonNode node = root.path(field);
        return node.isString() ? node.asString() : null;
    }

    private static String nullToEmpty(String value) {
        return value == null ? "" : value;
    }
}
