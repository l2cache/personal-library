package com.personallibrary.retrieval.web;

import java.time.Instant;
import java.util.List;

import com.personallibrary.retrieval.FoundPassage;
import com.personallibrary.retrieval.PassageRetriever;
import com.personallibrary.retrieval.RetrievalResult;
import com.personallibrary.retrieval.RetrievalSettings;
import com.personallibrary.retrieval.ScopeDocument;
import com.personallibrary.retrieval.ScopeResolution;
import com.personallibrary.retrieval.ScopeResolver;
import com.personallibrary.retrieval.SourceScope;
import com.personallibrary.shared.ApiException;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Schema;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/** Scope resolution ("This question will consult: ...") and passage search. */
@RestController
class SearchController {

    /**
     * What a scope means now. {@code scope} is the scope as it will be stored: a section scope carries the id and the
     * locator of the section in the current tree.
     */
    public record ScopeResolutionResponse(@Schema(nullable = true) ScopeDocument scope, String spaceKey,
            Instant resolvedAt, boolean usable, @Schema(nullable = true) ScopeResolution.Problem problem,
            List<ScopeResolution.ConsultedBook> books, int bookCount, List<ScopeResolution.Exclusion> excluded,
            int excludedCount, @Schema(nullable = true) ScopeResolution.SectionSpan section,
            @Schema(nullable = true) ScopeResolution.CollectionInfo collection) {

        static ScopeResolutionResponse of(ScopeResolution r) {
            return new ScopeResolutionResponse(r.scope() == null ? null : r.scope().document(), r.spaceKey(),
                    r.resolvedAt(), r.usable(), r.problem(), r.books(), r.bookCount(), r.excluded(),
                    r.excludedCount(), r.section(), r.collection());
        }
    }

    public record PassageSearchRequest(String query, ScopeDocument scope,
            @Schema(nullable = true) RetrievalSettings retrieval) {
    }

    public record PassageSearchResponse(RetrievalResult.Outcome outcome, String query, ScopeResolutionResponse scope,
            RetrievalSettings settings, List<FoundPassage> passages, List<RetrievalResult.Dropped> dropped,
            List<RetrievalResult.MissingBook> booksWithoutEvidence, RetrievalResult.RelevanceReport relevance,
            RetrievalResult.RerankReport rerank, RetrievalResult.Stats stats, List<RetrievalResult.Note> notes) {

        static PassageSearchResponse of(RetrievalResult r) {
            return new PassageSearchResponse(r.outcome(), r.query(), ScopeResolutionResponse.of(r.scope()),
                    r.settings(), r.passages(), r.dropped(), r.booksWithoutEvidence(), r.relevance(), r.rerank(), r.stats(),
                    r.notes());
        }
    }

    private final ScopeResolver resolver;
    private final PassageRetriever retriever;

    SearchController(ScopeResolver resolver, PassageRetriever retriever) {
        this.resolver = resolver;
        this.retriever = retriever;
    }

    @Operation(summary = "What a question with this scope will consult",
            description = "Resolves the scope now: the books (collections are evaluated at this moment), the section"
                    + " span, and every book that is left out with the reason. 200 also when the scope cannot be used"
                    + " (usable false, problem says why). The returned scope is the one to store; a section scope is"
                    + " completed with the section's locator. 400 SCOPE_INVALID for a malformed scope.")
    @PostMapping(path = "/api/scopes/resolve", consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    ScopeResolutionResponse resolve(@RequestBody ScopeDocument scope) {
        return ScopeResolutionResponse.of(resolver.resolve(SourceScope.of(scope)));
    }

    @Operation(summary = "Passages of the books that bear on a query, inside a scope",
            description = "Hybrid search in the active embedding space: the query is embedded as a query, the scope is"
                    + " resolved now, results are diversified across books, optionally filtered by relevance, and"
                    + " carry their place in the book. Outcome SCOPE_UNUSABLE (200) when nothing can be searched;"
                    + " 400 QUERY_EMPTY, QUERY_TOO_LONG, SCOPE_INVALID, RETRIEVAL_SETTINGS_INVALID.")
    @PostMapping(path = "/api/search/passages", consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    PassageSearchResponse search(@RequestBody PassageSearchRequest request) {
        SourceScope scope = SourceScope.of(request.scope());
        return PassageSearchResponse.of(retriever.retrieve(new PassageRetriever.Request(request.query(), scope,
                request.retrieval())));
    }

    @Operation(summary = "The default retrieval settings",
            description = "The effective values a search uses when the request gives none: derived ones are written"
                    + " out (perBookMax is half the limit rounded up, relevance.maxCandidates is 20 and at least the"
                    + " limit).")
    @GetMapping(path = "/api/search/defaults", produces = MediaType.APPLICATION_JSON_VALUE)
    RetrievalSettings defaults() {
        return RetrievalSettings.defaults().effective();
    }

    /** A setting or scope that fails validation inside the body is reported with its own code. */
    @ExceptionHandler(HttpMessageNotReadableException.class)
    ResponseEntity<Object> unreadable(HttpMessageNotReadableException e) throws HttpMessageNotReadableException {
        Throwable cause = e;
        while (cause != null && !(cause instanceof ApiException)) {
            cause = cause.getCause();
        }
        if (!(cause instanceof ApiException)) {
            // a value that is none of the known ones of an enum: name the property, with the code of what it belongs to
            for (Throwable c = e; c != null; c = c.getCause()) {
                if (c instanceof tools.jackson.databind.exc.InvalidFormatException invalid && !invalid.getPath().isEmpty()) {
                    String property = invalid.getPath().get(invalid.getPath().size() - 1).getPropertyName();
                    boolean mode = "mode".equals(property);
                    boolean kind = "kind".equals(property);
                    if (mode || kind) {
                        cause = new ApiException(HttpStatus.BAD_REQUEST, mode ? "RETRIEVAL_SETTINGS_INVALID"
                                : "SCOPE_INVALID", "\"" + invalid.getValue() + "\" is not a known "
                                        + (mode ? "search mode (HYBRID, VECTOR or FULL_TEXT)"
                                                : "scope kind (LIBRARY, COLLECTION, SELECTED_BOOKS, BOOK or SECTION)"));
                    }
                    break;
                }
            }
        }
        if (cause instanceof ApiException api) {
            org.springframework.http.ProblemDetail problem = org.springframework.http.ProblemDetail
                    .forStatusAndDetail(api.status(), api.getMessage());
            problem.setProperty("code", api.code());
            return ResponseEntity.status(api.status()).contentType(MediaType.APPLICATION_PROBLEM_JSON).body(problem);
        }
        org.springframework.http.ProblemDetail problem = org.springframework.http.ProblemDetail
                .forStatusAndDetail(HttpStatus.BAD_REQUEST, "The request body is not valid JSON of the expected shape");
        problem.setProperty("code", HttpStatus.BAD_REQUEST.name());
        return ResponseEntity.badRequest().contentType(MediaType.APPLICATION_PROBLEM_JSON).body(problem);
    }
}
