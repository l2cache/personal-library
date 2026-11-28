# Table-of-contents location

The `TOC_LOCATE` stage: where the table of contents of a book is. It finds the pages; reading them is a later concern.
Module `processing`.

## Code locations

- `processing/internal/TocLocateStage` - the decision order; `TocPageScorer` - page and run scoring;
  `TocLocations` - the `toc_location` table; public result `processing/TocLocation`, read through
  `ProcessingService.tocLocation`.
- Tests: `TocPageScorerTest`, `TocLocationIT` (back, front, none, user override, outline).

## Decision order

1. **Owner's pages** (`book.toc_page_ranges` from the upload): source `USER`, those ranges, no scoring.
2. **PDF outline** with at least 3 top-level entries: source `OUTLINE`, no page ranges (the outline is the contents).
3. **Scoring** of the stored text of the first 40 and the last 40 pages (all pages of a book of up to 80): source
   `SCORED` with the best run as the single range, or `NONE` when no page looks like contents.

## Scoring (`TocPageScorer`)

A page scores in 0..1 from a contents heading in its first lines in one of several languages (0.45), the share of lines
that end in a page reference after a title (0.45) and the share with dot leaders (0.10). A line whose number follows a
comma is an index entry and does not count. A page of at least 0.45 seeds a run; neighbouring pages join while their line
signals alone reach 0.30 (contents lists continue without a heading), up to 15 pages. A run's score is its best page.
The result lists all runs ranked by score (earlier page first on a tie) and an `ambiguous` flag: the best score is below
0.60 or the second run is within 0.10 of it. The stage uses the best run either way and stores the ranked candidates
(`toc_location.candidates`) with `ambiguous` so a later tie-break can use them.

## Rules

- The owner's pages MUST win over detection and the scorer MUST NOT run then. Reason: user-supplied values are never
  overridden.
- The scorer MUST NOT call a model; it only reports whether it was decisive.
- Pages that are not consecutive MUST NOT join a run. Reason: the front and back windows are far apart.
