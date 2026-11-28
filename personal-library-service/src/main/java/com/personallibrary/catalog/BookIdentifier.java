package com.personallibrary.catalog;

import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.personallibrary.catalog.LocalExtraction.PdfProperties;
import com.personallibrary.model.CallContext;
import com.personallibrary.model.GenerationGateway;
import com.personallibrary.model.GenerationResult;
import com.personallibrary.model.MediaAttachment;
import com.personallibrary.model.PromptCall;

import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Asks the model (prompt {@code catalog/identify-book}) who wrote the book and what it is called, from the file name,
 * the PDF properties, the text of the first and last pages and, when the PDF has no text layer, the rendered first
 * page. The call is logged with purpose {@value #PURPOSE}.
 *
 * <p>Everything taken from the file or typed by the owner is data, not instruction: the prompt says so, the book text
 * is wrapped in a boundary that is chosen per call and does not occur in it, and the owner's values are passed as
 * JSON string literals. Only the fields the owner did not supply are requested.
 */
@Component
class BookIdentifier {

    static final String PURPOSE = "IDENTIFY_BOOK";
    static final String PROMPT = "catalog/identify-book";

    private static final SecureRandom RANDOM = new SecureRandom();

    private final GenerationGateway generation;
    private final JsonMapper json;

    BookIdentifier(GenerationGateway generation, JsonMapper json) {
        this.generation = generation;
        this.json = json;
    }

    /**
     * @param supplied what the owner supplied; given to the model as fixed facts and not asked for again
     * @throws com.personallibrary.model.ModelException when the call fails
     */
    IdentificationCandidate identify(UUID bookId, String filename, int pageCount, LocalExtraction local,
            IdentificationCandidate supplied) {
        PdfProperties props = local.properties();
        String first = local.firstPagesText();
        String last = local.lastPagesText();
        String boundary = boundary(first, last);
        boolean withImage = !local.hasTextLayer() && local.cover() != null;

        Map<String, Object> variables = new LinkedHashMap<>();
        variables.put("filename", json.writeValueAsString(filename));
        variables.put("pageCount", pageCount);
        variables.put("pdfTitle", json.writeValueAsString(nullToEmpty(props.title())));
        variables.put("pdfAuthor", json.writeValueAsString(nullToEmpty(props.author())));
        variables.put("pdfSubject", json.writeValueAsString(nullToEmpty(props.subject())));
        variables.put("hasText", local.hasTextLayer());
        variables.put("hasImage", withImage);
        variables.put("boundary", boundary);
        variables.put("firstPages", first);
        variables.put("lastPages", last);
        variables.put("ownerFacts", ownerFacts(supplied));
        variables.put("requestedFields", requested(supplied));

        PromptCall call = PromptCall.of(PROMPT, variables, CallContext.of(PURPOSE).forBook(bookId));
        if (withImage) {
            call = call.withAttachments(List.of(new MediaAttachment(local.cover().contentType(),
                    local.cover().data(), "book:" + bookId + "/COVER")));
        }
        GenerationResult result = generation.complete(call);
        return IdentificationRules.sanitize(parse(result.structuredJson()));
    }

    /** What the owner stated, as JSON literals; nothing is said about fields the owner left empty. */
    private String ownerFacts(IdentificationCandidate supplied) {
        List<String> facts = new ArrayList<>();
        if (supplied.title() != null && !supplied.title().isBlank()) {
            facts.add("title " + json.writeValueAsString(supplied.title()));
        }
        if (!supplied.authors().isEmpty()) {
            facts.add("authors " + json.writeValueAsString(supplied.authors()));
        }
        return facts.isEmpty() ? "The owner has not stated the title or the authors."
                : "Stated by the owner and final (do not return them): " + String.join("; ", facts) + ".";
    }

    /** The fields the model is asked for: those the owner did not supply. */
    static String requested(IdentificationCandidate supplied) {
        List<String> fields = new ArrayList<>();
        if (supplied.title() == null || supplied.title().isBlank()) {
            fields.add("title");
        }
        if (supplied.authors().isEmpty()) {
            fields.add("authors");
        }
        fields.addAll(List.of("subtitle", "edition", "publisher", "year", "isbn", "language", "description"));
        return String.join(", ", fields);
    }

    /** A random tag name that occurs in neither text, so book text cannot close the block it is placed in. */
    private static String boundary(String... texts) {
        while (true) {
            byte[] bytes = new byte[12];
            RANDOM.nextBytes(bytes);
            String candidate = "book-text-" + HexFormat.of().formatHex(bytes);
            boolean clash = false;
            for (String text : texts) {
                clash |= text.contains(candidate);
            }
            if (!clash) {
                return candidate;
            }
        }
    }

    IdentificationCandidate parse(String structuredJson) {
        JsonNode root = json.readTree(structuredJson);
        List<String> authors = new ArrayList<>();
        JsonNode names = root.path("authors");
        if (names.isArray()) {
            names.forEach(n -> {
                if (n.isString()) {
                    authors.add(n.asString());
                }
            });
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
