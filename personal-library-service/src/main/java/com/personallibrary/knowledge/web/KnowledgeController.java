package com.personallibrary.knowledge.web;

import java.util.List;
import java.util.UUID;

import com.personallibrary.catalog.BookService;
import com.personallibrary.knowledge.BookOverlaps;
import com.personallibrary.knowledge.KnowledgeGraph;
import com.personallibrary.knowledge.WorkReferences;
import com.personallibrary.shared.BookId;

import io.swagger.v3.oas.annotations.Operation;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** The knowledge graph, the references and the overlaps the knowledge stages made. */
@RestController
@RequestMapping(produces = MediaType.APPLICATION_JSON_VALUE)
class KnowledgeController {

    public record ReferencesResponse(List<WorkReferences.WorkReference> references) {
    }

    public record CitedByResponse(List<WorkReferences.CitedBy> citedBy) {
    }

    public record OverlapsResponse(List<BookOverlaps.BookOverlap> overlaps) {
    }

    public record ConceptsResponse(List<KnowledgeGraph.ConceptLine> concepts) {
    }

    private final BookService books;
    private final KnowledgeGraph graph;
    private final WorkReferences references;
    private final BookOverlaps overlaps;

    KnowledgeController(BookService books, KnowledgeGraph graph, WorkReferences references, BookOverlaps overlaps) {
        this.books = books;
        this.graph = graph;
        this.references = references;
        this.overlaps = overlaps;
    }

    @Operation(summary = "What the knowledge stages made of a book",
            description = "Readiness for discovery (ready is true only for the text the book has now), counts of"
                    + " concepts (and how many the book shares with other books), mentions, relations, references,"
                    + " overlaps, what the extraction read and could not read (gaps, parts skipped on purpose with the"
                    + " reason), the model calls it cost by purpose, and the concepts of the book with an example"
                    + " mention each and the other books that have the concept.")
    @GetMapping("/api/books/{bookId}/knowledge")
    KnowledgeGraph.BookKnowledge knowledge(@PathVariable UUID bookId) {
        books.requireExists(new BookId(bookId));
        return graph.book(new BookId(bookId));
    }

    @Operation(summary = "The works the author of a book refers to",
            description = "Each work once, with the book of the library it is when there is one, and every place where the"
                    + " author names it (a PDF page and a reader link; exact: the quoted words were found there,"
                    + " otherwise the place is the chunk the model pointed at).")
    @GetMapping("/api/books/{bookId}/references")
    ReferencesResponse references(@PathVariable UUID bookId) {
        books.requireExists(new BookId(bookId));
        return new ReferencesResponse(references.of(new BookId(bookId)));
    }

    @Operation(summary = "The books of the library that refer to a book",
            description = "Each reference names the work as the citing book does and points to where it does.")
    @GetMapping("/api/books/{bookId}/cited-by")
    CitedByResponse citedBy(@PathVariable UUID bookId) {
        books.requireExists(new BookId(bookId));
        return new CitedByResponse(references.citedBy(new BookId(bookId)));
    }

    @Operation(summary = "The books that share content with a book",
            description = "For each book with overlapping sections: the share of each book's text in them and the pairs"
                    + " of sections with the shared topic, each side with a reader link.")
    @GetMapping("/api/books/{bookId}/overlaps")
    OverlapsResponse overlaps(@PathVariable UUID bookId) {
        books.requireExists(new BookId(bookId));
        return new OverlapsResponse(overlaps.of(new BookId(bookId)));
    }

    @Operation(summary = "One concept of the library",
            description = "The names it is known by, the books that speak of it with example mentions (what the author"
                    + " says, with a reader link) and the relations to other concepts. 404 CONCEPT_NOT_FOUND.")
    @GetMapping("/api/concepts/{conceptId}")
    KnowledgeGraph.ConceptDetail concept(@PathVariable UUID conceptId) {
        return graph.concept(conceptId);
    }

    @Operation(summary = "The concepts of the library",
            description = "The concepts spoken of in most books first; shared=true: only those of at least two books;"
                    + " q: names or aliases that contain the text. At most 200.")
    @GetMapping("/api/concepts")
    ConceptsResponse concepts(@RequestParam(defaultValue = "false") boolean shared,
            @RequestParam(required = false) String q, @RequestParam(defaultValue = "50") int limit) {
        return new ConceptsResponse(graph.concepts(shared, q, limit));
    }
}
