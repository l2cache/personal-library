package com.personallibrary.catalog.web;

import java.util.UUID;

import com.personallibrary.catalog.ExcerptPolicies;
import com.personallibrary.catalog.ExcerptPolicy;
import com.personallibrary.shared.ApiException;
import com.personallibrary.shared.BookId;

import io.swagger.v3.oas.annotations.Operation;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/** How much of a book a citation may quote. */
@RestController
class ExcerptPolicyController {

    public record ExcerptPolicyBody(ExcerptPolicy policy) {
    }

    private final ExcerptPolicies policies;

    ExcerptPolicyController(ExcerptPolicies policies) {
        this.policies = policies;
    }

    @Operation(summary = "How much of the book a citation may quote",
            description = "FULL (the supporting passage), SHORT (at most 400 characters, the default) or NONE.")
    @GetMapping(path = "/api/books/{id}/excerpt-policy", produces = MediaType.APPLICATION_JSON_VALUE)
    ExcerptPolicyBody get(@PathVariable UUID id) {
        return new ExcerptPolicyBody(policies.of(new BookId(id)));
    }

    @Operation(summary = "Sets how much of the book a citation may quote", description = "404 BOOK_NOT_FOUND.")
    @PutMapping(path = "/api/books/{id}/excerpt-policy", consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    ExcerptPolicyBody put(@PathVariable UUID id, @RequestBody ExcerptPolicyBody body) {
        if (body == null || body.policy() == null) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "EXCERPT_POLICY_INVALID",
                    "The policy is FULL, SHORT or NONE");
        }
        return new ExcerptPolicyBody(policies.set(new BookId(id), body.policy()));
    }
}
