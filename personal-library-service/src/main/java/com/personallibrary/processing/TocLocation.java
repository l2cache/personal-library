package com.personallibrary.processing;

import java.util.List;

import com.personallibrary.catalog.PageRange;

/**
 * Where the table of contents of a book is, as located by {@code TOC_LOCATE}.
 *
 * @param source     {@code USER} (pages given at upload), {@code OUTLINE} (the PDF outline is usable, no pages),
 *                   {@code SCORED} (best scored run of pages) or {@code NONE}
 * @param ranges     the contents pages; empty for {@code OUTLINE} and {@code NONE}
 * @param ambiguous  the scorer was not decisive (only for {@code SCORED})
 * @param candidates the ranked candidate runs of the scorer, best first (empty when the scorer did not run)
 */
public record TocLocation(Source source, List<PageRange> ranges, boolean ambiguous, List<Candidate> candidates) {

    public enum Source { USER, OUTLINE, SCORED, NONE }

    /** A run of consecutive pages that looks like a contents page, with its score in 0..1. */
    public record Candidate(int fromPage, int toPage, double score) {
    }
}
