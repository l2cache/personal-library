package com.personallibrary.model.web;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.personallibrary.model.ModelException;
import com.personallibrary.model.PromptDocument;
import com.personallibrary.model.PromptRepository;
import com.personallibrary.model.PromptRevision;
import com.personallibrary.model.PromptStatus;

import io.swagger.v3.oas.annotations.media.Schema;

/** The prompt registry: every prompt file with its validation state, and the stored revisions. */
@RestController
@RequestMapping(produces = MediaType.APPLICATION_JSON_VALUE)
class PromptsController {

    /**
     * One prompt file. When {@code error} is set the current content of the file is invalid and the other fields
     * describe the last valid revision (absent if there never was one).
     */
    record PromptInfo(String id, @Schema(nullable = true) String role, @Schema(nullable = true) Integer version,
            @Schema(nullable = true) String vendor, @Schema(nullable = true) String model, List<String> variables,
            boolean valid, @Schema(nullable = true) String error, @Schema(nullable = true) String origin,
            @Schema(nullable = true) String sha256, @Schema(nullable = true) UUID revisionId) {
    }

    record PromptRevisionInfo(UUID id, String promptId, int version, String sha256, Map<String, Object> frontmatter, String body,
            Instant firstSeenAt) {
    }

    private final PromptRepository prompts;

    PromptsController(PromptRepository prompts) {
        this.prompts = prompts;
    }

    @GetMapping("/api/prompts")
    List<PromptInfo> list() {
        return prompts.list().stream().map(PromptsController::view).toList();
    }

    /** Revisions of one prompt, newest first; the id contains slashes, so it is a query parameter. */
    @GetMapping("/api/prompts/revisions")
    List<PromptRevisionInfo> revisions(@RequestParam("promptId") String promptId) {
        return prompts.revisions(promptId).stream().map(PromptsController::view).toList();
    }

    @GetMapping("/api/prompt-revisions/{id}")
    PromptRevisionInfo revision(@PathVariable UUID id) {
        return prompts.revision(id).map(PromptsController::view).orElseThrow(
                () -> new ModelException(HttpStatus.NOT_FOUND, "PROMPT_REVISION_NOT_FOUND", "No such revision"));
    }

    private static PromptInfo view(PromptStatus s) {
        PromptDocument d = s.active();
        return new PromptInfo(s.id(), d == null ? null : d.role().key(), d == null ? null : d.version(),
                d == null ? null : d.vendor(), d == null ? null : d.model(), d == null ? List.of() : d.variables(),
                s.valid(), s.error(), d == null ? null : d.origin(), d == null ? null : d.sha256(),
                d == null ? null : d.revisionId());
    }

    private static PromptRevisionInfo view(PromptRevision r) {
        return new PromptRevisionInfo(r.id(), r.promptId(), r.version(), r.sha256(), r.frontmatter(), r.body(),
                r.firstSeenAt());
    }
}
