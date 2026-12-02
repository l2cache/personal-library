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
 * @param unsourced          sentences of a library-first or general answer that state something but name no passage and
 *                           are not marked as general knowledge: the answer does not say where they come from
 * @param weakEvidence       the relevance filter ran and judged none of the passages the model was given to bear on the
 *                           question (they were kept only to keep a minimum); the answer is told so
 * @param rerank             whether the reranker ordered the passages; {@code applied: false} with a {@code reason} when it was
 *                           asked for and could not run (the passages are then in the similarity order); null when no search was made
 * @param summaryScope       a summary of a whole book that was read from a selection of the stored summaries because there
 *                           are more of them than one answer is given; null otherwise
 */
public record AnswerReport(@Schema(nullable = true) RetrievalResult.Outcome outcome, List<RetrievalResult.Note> notes,
        List<RetrievalResult.MissingBook> booksWithoutEvidence, int droppedPassages,
        @Schema(nullable = true) RetrievalResult.RelevanceReport relevance, int passageCount, List<String> unknownLabels,
        @Schema(nullable = true) Support support, @Schema(nullable = true) UUID searchTraceId,
        List<UnsourcedSentence> unsourced, boolean weakEvidence, @Schema(nullable = true) SummaryScope summaryScope,
        @Schema(nullable = true) RetrievalResult.RerankReport rerank) {

    public AnswerReport {
        notes = List.copyOf(notes);
        booksWithoutEvidence = List.copyOf(booksWithoutEvidence);
        unknownLabels = List.copyOf(unknownLabels);
        unsourced = unsourced == null ? List.of() : List.copyOf(unsourced);
    }

    /** The report of a question that has not searched yet. */
    public static AnswerReport started(UUID traceId) {
        return new AnswerReport(null, List.of(), List.of(), 0, null, 0, List.of(), null, traceId, List.of(), false, null, null);
    }

    /** The report with what the search found. */
    public AnswerReport searched(RetrievalResult result, int passageCount, boolean weakEvidence) {
        return new AnswerReport(result.outcome(), result.notes(), result.booksWithoutEvidence(), result.dropped().size(),
                result.relevance(), passageCount, unknownLabels, support, result.stats().traceId(), unsourced,
                weakEvidence, summaryScope, result.rerank());
    }

    /** The report of a search that could not be made because the scope cannot be used. */
    public AnswerReport scopeUnusable() {
        return new AnswerReport(RetrievalResult.Outcome.SCOPE_UNUSABLE, List.of(), List.of(), 0, null, 0, List.of(), null,
                searchTraceId, List.of(), false, summaryScope, null);
    }

    /** The report with what reading and checking the finished answer found. */
    public AnswerReport answered(List<String> unknownLabels, Support support, List<UnsourcedSentence> unsourced) {
        return new AnswerReport(outcome, notes, booksWithoutEvidence, droppedPassages, relevance, passageCount,
                unknownLabels, support, searchTraceId, unsourced, weakEvidence, summaryScope, rerank);
    }

    /** The report of a summary that was read from {@code shown} of {@code total} section summaries. */
    public AnswerReport summarised(SummaryScope scope) {
        return new AnswerReport(outcome, notes, booksWithoutEvidence, droppedPassages, relevance, passageCount,
                unknownLabels, support, searchTraceId, unsourced, weakEvidence, scope, rerank);
    }

    /**
     * How much of a book's stored summaries one summary answer was given: the summaries of its sections (chapters and
     * leaf sections; the book's own summary not counted) shown to the model, of all that are stored.
     */
    public record SummaryScope(int shown, int total) {
    }

    /**
     * A sentence that states something without saying where it comes from.
     *
     * @param start index of the sentence in the answer text (UTF-16 units); {@code end} is exclusive
     */
    public record UnsourcedSentence(int start, int end, String text) {
    }

    public enum SupportStatus {
        /** Every sentence was checked (or none needed checking). */
        CHECKED,
        /** Some sentences could not be checked (more than the limit, or no usable verdict); the rest were. */
        PARTIAL,
        /**
         * The check or the repair pass could not be made (vendor unavailable, a failure): nothing is claimed about what
         * was not checked; {@code reason} says what.
         */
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
     * @param applied           sentences the answer marked as application to the owner's problem (not from the books)
     *                          that the check passed as such; counted apart from the checked sentences it supports
     */
    public record Support(SupportStatus status, int checkedSentences, int flaggedFirst, boolean repaired, int unchecked,
            @Schema(nullable = true) String reason, int applied) {
        public Support(SupportStatus status, int checkedSentences, int flaggedFirst, boolean repaired, int unchecked,
                String reason) {
            this(status, checkedSentences, flaggedFirst, repaired, unchecked, reason, 0);
        }
    }
}
