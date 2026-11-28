package com.personallibrary.system.web;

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

/** The prompt files and their stored revisions. */
@RestController
@RequestMapping(produces = MediaType.APPLICATION_JSON_VALUE)
class PromptsController {

    /**
     * One prompt file. When {@code error} is set the current content of the file is invalid and the other fields
     * describe the revision in use (absent if there never was one). {@code warning} remarks on a valid revision.
     */
    record PromptInfo(String id, @Schema(nullable = true) String role, @Schema(nullable = true) Integer version,
            @Schema(nullable = true) String vendor, @Schema(nullable = true) String model, List<String> variables,
            boolean valid, @Schema(nullable = true) String error, @Schema(nullable = true) String warning,
            @Schema(nullable = true) String origin, @Schema(nullable = true) String sha256,
            @Schema(nullable = true) UUID revisionId) {
    }

    /** @param active this revision is the one in use now */
    record PromptRevisionInfo(UUID id, String promptId, int version, String sha256, Map<String, Object> frontmatter,
            String body, Instant firstSeenAt, Instant lastActivatedAt, boolean active) {
    }

    private final PromptRepository prompts;

    PromptsController(PromptRepository prompts) {
        this.prompts = prompts;
    }

    @GetMapping("/api/prompts")
    List<PromptInfo> list() {
        return prompts.list().stream().map(PromptsController::view).toList();
    }

    /**
     * Revisions of one prompt, the one activated last first. The id contains slashes and a path variable cannot
     * span them in front of a following segment, so it is a query parameter.
     */
    @GetMapping("/api/prompts/revisions")
    List<PromptRevisionInfo> revisions(@RequestParam("promptId") String promptId) {
        UUID activeId = activeRevision(promptId);
        return prompts.revisions(promptId).stream().map(r -> view(r, r.id().equals(activeId))).toList();
    }

    @GetMapping("/api/prompt-revisions/{id}")
    PromptRevisionInfo revision(@PathVariable UUID id) {
        PromptRevision revision = prompts.revision(id).orElseThrow(
                () -> new ModelException(HttpStatus.NOT_FOUND, "PROMPT_REVISION_NOT_FOUND", "No such revision"));
        return view(revision, id.equals(activeRevision(revision.promptId())));
    }

    private UUID activeRevision(String promptId) {
        try {
            PromptDocument active = prompts.status(promptId).active();
            return active == null ? null : active.revisionId();
        } catch (ModelException e) {
            return null; // the file is gone; its stored revisions remain readable
        }
    }

    private static PromptInfo view(PromptStatus s) {
        PromptDocument d = s.active();
        return new PromptInfo(s.id(), d == null ? null : d.role().key(), d == null ? null : d.version(),
                d == null ? null : d.vendor(), d == null ? null : d.model(), d == null ? List.of() : d.variables(),
                s.valid(), s.error(), s.warning(), d == null ? null : d.origin(), d == null ? null : d.sha256(),
                d == null ? null : d.revisionId());
    }

    private static PromptRevisionInfo view(PromptRevision r, boolean active) {
        return new PromptRevisionInfo(r.id(), r.promptId(), r.version(), r.sha256(), r.frontmatter(), r.body(),
                r.firstSeenAt(), r.lastActivatedAt(), active);
    }
}
