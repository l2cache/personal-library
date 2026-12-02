package com.personallibrary.discovery.internal;

import java.util.List;
import java.util.UUID;

import com.personallibrary.conversation.ModelSelection;
import com.personallibrary.discovery.Discovery;
import com.personallibrary.discovery.DiscoveryRun;
import com.personallibrary.discovery.GraphViews;
import com.personallibrary.shared.ApiException;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

@Service
class DefaultDiscovery implements Discovery {

    private final DiscoveryLibrary library;
    private final SubjectBooksFinder subjects;
    private final PrerequisitesFinder prerequisites;
    private final NextReadsFinder nextReads;
    private final ConceptChaptersReader chapters;
    private final ApproachesFinder approaches;
    private final OverlapViewer overlapViewer;
    private final RelatedBooksFinder related;
    private final DiscoveryRuns runs;
    private final JdbcClient jdbc;
    private final LibraryMapReader libraryMap;
    private final DependenciesReader dependencies;
    private final BookConceptGraphReader conceptGraph;
    private final ConceptNeighbourhoodReader neighbourhood;

    DefaultDiscovery(DiscoveryLibrary library, SubjectBooksFinder subjects, PrerequisitesFinder prerequisites,
            NextReadsFinder nextReads, ConceptChaptersReader chapters, ApproachesFinder approaches,
            OverlapViewer overlapViewer, RelatedBooksFinder related, DiscoveryRuns runs, JdbcClient jdbc,
            LibraryMapReader libraryMap, DependenciesReader dependencies, BookConceptGraphReader conceptGraph,
            ConceptNeighbourhoodReader neighbourhood) {
        this.libraryMap = libraryMap;
        this.dependencies = dependencies;
        this.conceptGraph = conceptGraph;
        this.neighbourhood = neighbourhood;
        this.approaches = approaches;
        this.overlapViewer = overlapViewer;
        this.related = related;
        this.library = library;
        this.subjects = subjects;
        this.prerequisites = prerequisites;
        this.nextReads = nextReads;
        this.chapters = chapters;
        this.runs = runs;
        this.jdbc = jdbc;
    }

    /** Books named by the overview; the coverage counts all of them. */
    static final int OVERVIEW_BOOKS = 100;

    @Override
    public DiscoveryRun.DiscoveryOverview overview() {
        DiscoveryLibrary.Snapshot snapshot = library.snapshot();
        int concepts = 0;
        int shared = 0;
        if (!snapshot.ready().isEmpty()) {
            int[] counts = jdbc.sql("""
                    SELECT count(*), count(*) FILTER (WHERE books >= 2) FROM (SELECT count(DISTINCT book_id) AS books
                    FROM concept_mention WHERE book_id = ANY (:ready) GROUP BY concept_id) x""")
                    .param("ready", snapshot.readyIds().toArray(UUID[]::new))
                    .query((rs, n) -> new int[] {rs.getInt(1), rs.getInt(2)}).single();
            concepts = counts[0];
            shared = counts[1];
        }
        return new DiscoveryRun.DiscoveryOverview(snapshot.coverage(), snapshot.notes(),
                snapshot.ready().stream().limit(OVERVIEW_BOOKS).toList(), concepts, shared);
    }

    @Override
    public DiscoveryRun subjectBooks(String subject, Integer limit) {
        String text = text(subject, "subject", MAX_SUBJECT_CHARS);
        return subjects.find(text, limit(limit, SubjectBooksFinder.DEFAULT_LIMIT, SubjectBooksFinder.MAX_LIMIT));
    }

    @Override
    public DiscoveryRun prerequisites(String topic, ModelSelection model) {
        return prerequisites.find(text(topic, "topic", MAX_SUBJECT_CHARS), model);
    }

    @Override
    public DiscoveryRun nextReads(String question, Integer limit, ModelSelection model) {
        return nextReads.find(text(question, "question", MAX_QUESTION_CHARS),
                limit(limit, NextReadsFinder.DEFAULT_LIMIT, NextReadsFinder.MAX_LIMIT), model);
    }

    @Override
    public DiscoveryRun alternatives(String topic, ModelSelection model) {
        return approaches.find(text(topic, "topic", MAX_SUBJECT_CHARS), ApproachesFinder.ALTERNATIVE, model);
    }

    @Override
    public DiscoveryRun conflicts(String topic, ModelSelection model) {
        return approaches.find(text(topic, "topic", MAX_SUBJECT_CHARS), ApproachesFinder.CONFLICTING, model);
    }

    @Override
    public DiscoveryRun.BookPairOverlap overlap(UUID bookA, UUID bookB) {
        return overlapViewer.view(bookA, bookB);
    }

    @Override
    public DiscoveryRun.RelatedBooks relatedBooks(UUID bookId, Integer limit) {
        return related.find(bookId, limit);
    }

    @Override
    public DiscoveryRun run(UUID id) {
        return runs.find(id).orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "DISCOVERY_RUN_NOT_FOUND",
                "No such discovery run"));
    }

    @Override
    public void deleteRun(UUID id) {
        if (!runs.delete(id)) {
            throw new ApiException(HttpStatus.NOT_FOUND, "DISCOVERY_RUN_NOT_FOUND", "No such discovery run");
        }
    }

    @Override
    public List<DiscoveryRun.DiscoveryRunLine> runs(int limit) {
        return runs.list(Math.max(1, Math.min(limit, 200)));
    }

    @Override
    public DiscoveryRun.ConceptChapters conceptChapters(UUID conceptId) {
        return chapters.read(conceptId);
    }

    @Override
    public GraphViews.LibraryMap libraryMap(UUID collectionId, UUID categoryId, String kinds, Integer perBook) {
        return libraryMap.read(collectionId, categoryId, kinds, perBook);
    }

    @Override
    public GraphViews.BookDependencies dependencies(UUID bookId, Integer depth) {
        return dependencies.read(bookId, depth);
    }

    @Override
    public GraphViews.BookConceptGraph bookConceptGraph(UUID bookId, Integer limit) {
        return conceptGraph.read(bookId, limit);
    }

    @Override
    public GraphViews.ConceptNeighbourhood conceptNeighbourhood(UUID conceptId, String types, Integer limit) {
        return neighbourhood.read(conceptId, types, limit);
    }

    private static String text(String value, String name, int max) {
        String text = value == null ? "" : value.strip().replaceAll("\\s+", " ");
        if (text.isEmpty()) {
            throw invalid("The " + name + " is empty");
        }
        if (text.length() > max) {
            throw invalid("The " + name + " has more than " + max + " characters");
        }
        return text;
    }

    private static int limit(Integer value, int fallback, int max) {
        if (value == null) {
            return fallback;
        }
        if (value < 1 || value > max) {
            throw invalid("The limit is between 1 and " + max);
        }
        return value;
    }

    private static ApiException invalid(String message) {
        return new ApiException(HttpStatus.BAD_REQUEST, "DISCOVERY_INPUT_INVALID", message);
    }
}
