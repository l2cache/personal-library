package com.personallibrary.conversation;

import java.util.List;
import java.util.UUID;

import com.personallibrary.retrieval.RetrievalResult;

import io.swagger.v3.oas.annotations.media.Schema;

/**
 * What the work behind an answer reported, kept with the message so the owner can see why an answer says what it says:
 * what the search found and left out, whether the relevance filter ran, and what the claim check did.
 *
 * @param outcome            the search outcome ({@code FOUND}, {@code NO_MATCHES}, {@code SCOPE_UNUSABLE}); null when no search
 *                           was made
 * @param notes              the notes of the search ({@code NO_RELEVANT_PASSAGE_IN_BOOKS}, ...)
 * @param booksWithoutEvidence books of the scope that contributed no passage: "no relevant passage found in ..."
 * @param droppedPassages    passages the relevance filter judged not relevant
 * @param passageCount       passages given to the model
 * @param unknownLabels      labels the model cited that it was not given; the markers were dropped
 * @param support            the claim check of a strict answer; null in the other modes
 */
public record AnswerReport(@Schema(nullable = true) RetrievalResult.Outcome outcome, List<RetrievalResult.Note> notes,
        List<RetrievalResult.MissingBook> booksWithoutEvidence, int droppedPassages,
        @Schema(nullable = true) RetrievalResult.RelevanceReport relevance, int passageCount, List<String> unknownLabels,
        @Schema(nullable = true) Support support, @Schema(nullable = true) UUID searchTraceId) {

    public AnswerReport {
        notes = List.copyOf(notes);
        booksWithoutEvidence = List.copyOf(booksWithoutEvidence);
        unknownLabels = List.copyOf(unknownLabels);
    }

    public enum SupportStatus {
        /** Every sentence was checked (or none needed checking). */
        CHECKED,
        /** The check could not be made (vendor unavailable): nothing is claimed about the answer's support. */
        UNAVAILABLE,
        /** No check was made: there was nothing to check or no sources. */
        SKIPPED
    }

    /**
     * The strict-mode claim check.
     *
     * @param checkedSentences  sentences the check looked at
     * @param flaggedFirst      sentences it flagged in the answer as first written
     * @param repaired          a repair pass was made
     * @param unchecked         sentences the decision gave no usable answer for
     * @param reason            why the check was unavailable
     */
    public record Support(SupportStatus status, int checkedSentences, int flaggedFirst, boolean repaired, int unchecked,
            @Schema(nullable = true) String reason) {
    }
}
