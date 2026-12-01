package com.personallibrary.discovery;

import java.util.List;
import java.util.UUID;

import com.personallibrary.conversation.ModelSelection;

/**
 * Discovery over the books that are ready for discovery: where to start for a subject, what to understand first, what to
 * read next and where books speak of the same concept. Each query is stored as a {@link DiscoveryRun} with the passages
 * it rests on as citations; every result says which books it could not use and which it used only in part.
 */
public interface Discovery {

    int MAX_SUBJECT_CHARS = 500;
    int MAX_QUESTION_CHARS = 2000;

    /** What discovery can use now. */
    DiscoveryRun.DiscoveryOverview overview();

    /**
     * Ranks the ready books for the subject.
     *
     * @param limit books in the ranking, null for the default
     * @throws com.personallibrary.shared.ApiException {@code DISCOVERY_INPUT_INVALID} (400)
     */
    DiscoveryRun subjectBooks(String subject, Integer limit);

    /**
     * What to understand before the topic, from the prerequisites the authors state, each with an explanation.
     *
     * @param model the generation model for the explanations; null: the prompt file's model
     * @throws com.personallibrary.shared.ApiException {@code DISCOVERY_INPUT_INVALID}, {@code MODEL_SELECTION_INVALID},
     *                                                  {@code MODEL_NOT_IN_CATALOG} (400)
     */
    DiscoveryRun prerequisites(String topic, ModelSelection model);

    /**
     * Unfinished ready books to read next for the question, each with a reason tied to it.
     *
     * @throws com.personallibrary.shared.ApiException as {@link #prerequisites}
     */
    DiscoveryRun nextReads(String question, Integer limit, ModelSelection model);

    /**
     * Alternative solutions to a problem, each author's approach with the passages and assumptions it rests on: pairs of
     * statements of different authors on the same concepts that the stance decision confirmed as alternatives.
     *
     * @throws com.personallibrary.shared.ApiException as {@link #prerequisites}
     */
    DiscoveryRun alternatives(String topic, ModelSelection model);

    /**
     * Conflicting opinions on a topic: pairs of statements of different authors that the stance decision confirmed as
     * conflicting, each side with its own passages.
     *
     * @throws com.personallibrary.shared.ApiException as {@link #prerequisites}
     */
    DiscoveryRun conflicts(String topic, ModelSelection model);

    /**
     * What two books share, with sample passages from each side; not stored, no model call.
     *
     * @throws com.personallibrary.shared.ApiException {@code DISCOVERY_INPUT_INVALID} (400), {@code BOOK_NOT_FOUND} (404)
     */
    DiscoveryRun.BookPairOverlap overlap(UUID bookA, UUID bookB);

    /**
     * The books related to a book, each with the reasons; before the book is ready for discovery by author and category only.
     *
     * @param limit null for the default
     * @throws com.personallibrary.shared.ApiException {@code DISCOVERY_INPUT_INVALID} (400), {@code BOOK_NOT_FOUND} (404)
     */
    DiscoveryRun.RelatedBooks relatedBooks(UUID bookId, Integer limit);

    /**
     * @throws com.personallibrary.shared.ApiException {@code DISCOVERY_RUN_NOT_FOUND} (404)
     */
    DiscoveryRun run(UUID id);

    /**
     * Deletes a run with its citations.
     *
     * @throws com.personallibrary.shared.ApiException {@code DISCOVERY_RUN_NOT_FOUND} (404)
     */
    void deleteRun(UUID id);

    /** The newest runs, at most {@code limit}. */
    List<DiscoveryRun.DiscoveryRunLine> runs(int limit);

    /**
     * The sections of the ready books that speak of the concept.
     *
     * @throws com.personallibrary.shared.ApiException {@code CONCEPT_NOT_FOUND} (404)
     */
    DiscoveryRun.ConceptChapters conceptChapters(UUID conceptId);
}
