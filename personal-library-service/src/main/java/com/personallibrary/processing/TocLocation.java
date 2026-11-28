package com.personallibrary.processing;

import java.util.List;
import java.util.UUID;

import com.personallibrary.catalog.PageRange;

/**
 * Where the table of contents of a book is, as located by {@code TOC_LOCATE}.
 *
 * @param source     {@code USER} (pages given at upload), {@code OUTLINE} (the PDF outline is usable, no pages),
 *                   {@code SCORED} (best scored run of pages) or {@code NONE}
 * @param ranges     the contents pages; empty for {@code OUTLINE} and {@code NONE}
 * @param ambiguous  the scorer was not decisive (only for {@code SCORED})
 * @param candidates the ranked candidate runs of the scorer, preferred first (empty when the scorer did not run)
 * @param decisionCallId the {@code llm_call} row of the contents-page decision that chose {@code ranges} among
 *                       ambiguous candidates; null when no decision was needed or it accepted no page
 */
public record TocLocation(Source source, List<PageRange> ranges, boolean ambiguous, List<Candidate> candidates,
        UUID decisionCallId) {

    public enum Source { USER, OUTLINE, SCORED, NONE }

    /**
     * A run of consecutive pages that looks like a contents page.
     *
     * @param score   0..1
     * @param entries lines of the run that are contents entries
     * @param depth   deepest numbering level among the entries ({@code 1.2.3} is 3), 1 when entries are not numbered
     */
    public record Candidate(int fromPage, int toPage, double score, int entries, int depth) {
    }
}
