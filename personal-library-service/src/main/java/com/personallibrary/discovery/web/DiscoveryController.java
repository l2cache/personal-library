package com.personallibrary.discovery.web;

import java.util.List;
import java.util.UUID;

import com.personallibrary.conversation.ModelSelection;
import com.personallibrary.discovery.Discovery;
import com.personallibrary.discovery.DiscoveryRun;

import io.swagger.v3.oas.annotations.Operation;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** Discovery queries over the books that are ready for discovery. */
@RestController
@RequestMapping(produces = MediaType.APPLICATION_JSON_VALUE)
class DiscoveryController {

    public record SubjectBooksRequest(String subject, Integer limit) {
    }

    public record PrerequisitesRequest(String topic, ModelSelection model) {
    }

    public record NextReadsRequest(String question, Integer limit, ModelSelection model) {
    }

    public record ApproachesRequest(String topic, ModelSelection model) {
    }

    public record RunsResponse(List<DiscoveryRun.DiscoveryRunLine> runs) {
    }

    private final Discovery discovery;

    DiscoveryController(Discovery discovery) {
        this.discovery = discovery;
    }

    @Operation(summary = "What discovery can use now",
            description = "The books ready for discovery (the only ones a query uses) with how completely each was read, the"
                    + " books that are not ready with the reason, and how many concepts the ready books speak of and"
                    + " share. A screen shows it to explain an empty result before a question is asked.")
    @GetMapping("/api/discovery/overview")
    DiscoveryRun.DiscoveryOverview overview() {
        return discovery.overview();
    }

    @Operation(summary = "Find a starting point: the books that cover a subject",
            description = "Ranks the books ready for discovery by how much their passages bear on the subject (passage"
                    + " search and relevance decision) and how much they speak of the concepts it is about (knowledge"
                    + " graph); each book carries its best passages as citations and the places of the concepts. No"
                    + " generation call. The result lists the books without evidence and says why it is empty or partial."
                    + " The run is stored. 400 DISCOVERY_INPUT_INVALID.")
    @PostMapping(path = "/api/discovery/subject-books", consumes = MediaType.APPLICATION_JSON_VALUE)
    @ResponseStatus(HttpStatus.CREATED)
    DiscoveryRun subjectBooks(@RequestBody SubjectBooksRequest body) {
        return discovery.subjectBooks(body.subject(), body.limit());
    }

    @Operation(summary = "What to understand before a topic",
            description = "The prerequisites the authors of the ready books state for the concepts the topic matches (up to"
                    + " three levels), each with where books explain it and, from the passages the relation rests on, a"
                    + " short explanation checked against them. Without a stated prerequisite the result says so and"
                    + " lists where the topic is explained. The optional model selects the generation model of the"
                    + " explanations. The run is stored. 400 DISCOVERY_INPUT_INVALID, MODEL_SELECTION_INVALID,"
                    + " MODEL_NOT_IN_CATALOG.")
    @PostMapping(path = "/api/discovery/prerequisites", consumes = MediaType.APPLICATION_JSON_VALUE)
    @ResponseStatus(HttpStatus.CREATED)
    DiscoveryRun prerequisites(@RequestBody PrerequisitesRequest body) {
        return discovery.prerequisites(body.topic(), body.model());
    }

    @Operation(summary = "What should I read next?",
            description = "Ranks the ready books the owner has not finished for the question (passages, concepts, books that"
                    + " the owner's finished or current books refer to; less when much overlaps a finished book) and"
                    + " gives a reason for each, tied to the question and checked against the passages it cites. Finished"
                    + " books are listed apart. The optional model selects the generation model of the reasons. The run"
                    + " is stored. 400 DISCOVERY_INPUT_INVALID, MODEL_SELECTION_INVALID, MODEL_NOT_IN_CATALOG.")
    @PostMapping(path = "/api/discovery/next-reads", consumes = MediaType.APPLICATION_JSON_VALUE)
    @ResponseStatus(HttpStatus.CREATED)
    DiscoveryRun nextReads(@RequestBody NextReadsRequest body) {
        return discovery.nextReads(body.question(), body.limit(), body.model());
    }

    @Operation(summary = "Compare approaches: alternative solutions to a problem",
            description = "For the concepts the topic is about, pairs of statements that different authors (the author units of"
                    + " the catalog) of the ready books are recorded as making are judged by the stance decision; the pairs"
                    + " confirmed as alternatives are items, each author's side with a position and assumptions written"
                    + " from that author's passage and checked against it. Pairs of another stance, unsure or undecided are"
                    + " listed apart. Says why it is empty. The optional model selects the generation model. The run is"
                    + " stored. 400 DISCOVERY_INPUT_INVALID, MODEL_SELECTION_INVALID, MODEL_NOT_IN_CATALOG.")
    @PostMapping(path = "/api/discovery/alternatives", consumes = MediaType.APPLICATION_JSON_VALUE)
    @ResponseStatus(HttpStatus.CREATED)
    DiscoveryRun alternatives(@RequestBody ApproachesRequest body) {
        return discovery.alternatives(body.topic(), body.model());
    }

    @Operation(summary = "Compare approaches: conflicting opinions on a topic",
            description = "As alternatives, but the items are the pairs the stance decision confirmed as conflicting; pairs"
                    + " judged agreeing, alternative or unrelated are never presented as conflicts. The run is stored."
                    + " 400 DISCOVERY_INPUT_INVALID, MODEL_SELECTION_INVALID, MODEL_NOT_IN_CATALOG.")
    @PostMapping(path = "/api/discovery/conflicts", consumes = MediaType.APPLICATION_JSON_VALUE)
    @ResponseStatus(HttpStatus.CREATED)
    DiscoveryRun conflicts(@RequestBody ApproachesRequest body) {
        return discovery.conflicts(body.topic(), body.model());
    }

    @Operation(summary = "What two books share",
            description = "Score and shares of the overlap the indexing worked out, the topics and the pairs of sections with"
                    + " the passages that brought them together (one from each side, within each book's excerpt policy,"
                    + " with reader links). A book that is not ready for discovery has no overlap yet and the result says"
                    + " so. Reads stored data only. 400 DISCOVERY_INPUT_INVALID, 404 BOOK_NOT_FOUND.")
    @GetMapping("/api/discovery/overlap")
    DiscoveryRun.BookPairOverlap overlap(@RequestParam UUID bookA, @RequestParam UUID bookB) {
        return discovery.overlap(bookA, bookB);
    }

    @Operation(summary = "Related books",
            description = "Books that overlap the book, speak of the same concepts, refer to it or are referred to by it (only"
                    + " when it is ready for discovery), or share an author or category, each with its reasons. 404"
                    + " BOOK_NOT_FOUND, 400 DISCOVERY_INPUT_INVALID.")
    @GetMapping("/api/books/{bookId}/related")
    DiscoveryRun.RelatedBooks related(@PathVariable UUID bookId, @RequestParam(required = false) Integer limit) {
        return discovery.relatedBooks(bookId, limit);
    }

    @Operation(summary = "A stored discovery run with its citations", description = "404 DISCOVERY_RUN_NOT_FOUND.")
    @GetMapping("/api/discovery/runs/{id}")
    DiscoveryRun run(@PathVariable UUID id) {
        return discovery.run(id);
    }

    @Operation(summary = "Delete a discovery run and its citations", description = "204; 404 DISCOVERY_RUN_NOT_FOUND.")
    @DeleteMapping("/api/discovery/runs/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void deleteRun(@PathVariable UUID id) {
        discovery.deleteRun(id);
    }

    @Operation(summary = "The newest discovery runs")
    @GetMapping("/api/discovery/runs")
    RunsResponse runs(@RequestParam(defaultValue = "20") int limit) {
        return new RunsResponse(discovery.runs(limit));
    }

    @Operation(summary = "Where the books speak of a concept: its sections, book by book",
            description = "Sections of the books ready for discovery that mention the concept, in reading order, with what"
                    + " the author says there and a reader link; books that speak of it but are not ready are listed apart."
                    + " Says when only one book speaks of it. 404 CONCEPT_NOT_FOUND.")
    @GetMapping("/api/concepts/{id}/chapters")
    DiscoveryRun.ConceptChapters chapters(@PathVariable UUID id) {
        return discovery.conceptChapters(id);
    }
}
