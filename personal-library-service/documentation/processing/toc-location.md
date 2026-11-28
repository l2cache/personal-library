# Table-of-contents location

The `TOC_LOCATE` stage: where the table of contents of a book is. It finds the pages and reports how sure it is; it does not read the entries.
Module `processing`.

## Code locations

- `processing/internal/TocLocateStage` - the decision order; `TocPageScorer` - page and run scoring;
  `TocLocations` - the `toc_location` table; public result `processing/TocLocation`, read through
  `ProcessingService.tocLocation`.
- Tests: `TocPageScorerTest`, `TocHeadingsTest` (every heading form, headingless pages, brief versus detailed),
  `TocLocationIT` (back, front, none, user override, outline), `AmbiguousTocPageDecisionIT`.

## Decision order

1. **Owner's pages** (`book.toc_page_ranges` from the upload): source `USER`, those ranges, no scoring.
2. **A rich PDF outline** (`TocLocateStage.RICH_OUTLINE_ENTRIES` entries or more, with at least 3 top-level ones):
   source `OUTLINE`, no page ranges (the outline is the contents, no model call).
3. **Scoring** of the stored text of the first and last `TocPageScorer.WINDOW` pages (all pages of a shorter book):
   source `SCORED` with the best run as the single range. A coarse outline (usable but not rich) does not take
   precedence over a printed contents: both are kept and `SECTION_MAP` compares them
   ([toc-and-sections.md](toc-and-sections.md)).
4. **No page looks like contents**: the coarse outline when there is one (source `OUTLINE`), else `NONE`.

## Scoring (`TocPageScorer`)

A page scores in 0..1 from a contents heading in its first six lines (0.45), the share of lines that end in a page
reference after a title (0.45) and the share with dot leaders (0.10). A line whose number follows a comma is an index
entry and does not count.

- **Headings** (`TocPageScorer.HEADING_TITLES`, a data table of patterns, matched case-insensitively and alone on a
  line): Contents, Table of Contents, and the qualified forms Brief, Detailed, Short, Full, Analytical, Abridged,
  Expanded and Summary Contents, Contents in Brief / Detail / Outline / Summary; Inhalt, Inhaltsverzeichnis,
  Inhaltsübersicht, Table des matières, Sommaire, Índice, Indice, Sumário, Tabla de contenidos, Contenido, Inhoud,
  Spis treści, Obsah, Innehåll, Innhold, Sisällys, Содержание, Оглавление, Зміст, and the CJK forms 目次, 目录, 內容, 목차.
  Adding a language is adding one pattern to the table.
- **Seeds.** A page of at least 0.45 seeds a run. A page without a heading seeds one too when it has at least 8 entry
  lines and at least 60 % of its lines are entries (a contents list that starts on a page without the heading).
  Neighbouring pages join while their line signals alone reach 0.30, up to 15 pages. A run's score is its best page;
  its `entries` is the number of entry lines and its `depth` the deepest numbering level (`1.2.3` is 3, unnumbered is 1).
- **Brief and detailed contents.** Among the runs that score at least 0.50, the one that is clearly more detailed than
  every other (at least 1.5 times the entries and not shallower, or deeper with at least as many entries) is moved
  first. The choice is clear-cut, and `ambiguous` false, only when its score is at least 0.60 and it has at least twice
  the entries of each other run. Otherwise `ambiguous` is true. Without such a run the order is by score (earlier page
  first on a tie) and `ambiguous` is true when the best score is below 0.60 or the second run is within 0.10 of it.

The stage uses the first run as the range, unless the scorer was `ambiguous`: then the decision `processing/toc-page`
chooses among the candidate pages and its run is the range (`toc_location.decision_call_id` is the decision's call row;
see
[toc-and-sections.md](toc-and-sections.md)). The owner's pages and the outline never reach the decision. The stage
stores all ranked candidates (`toc_location.candidates`: pages, score, entries, depth) with `ambiguous`, so both a
brief and a detailed contents stay available, and `SECTION_MAP` can read the next candidate when the chosen run cannot
be placed. A decision that fails (the vendor cannot be reached) keeps the scorer's best run; the stage summary says so
and the
stage ends degraded ([toc-and-sections.md](toc-and-sections.md)), so a retry asks again. The stage is at version 2
(`Stage.version()`): books located before the tie-break existed are located again on the next start, with the stages
behind it.

## Rules

- The owner's pages MUST win over detection and the scorer MUST NOT run then. Reason: user-supplied values are never
  overridden.
- The scorer MUST NOT call a model; it only reports whether it was decisive. The decision is called by `TocLocateStage`,
  never by the scorer.
- Pages that are not consecutive MUST NOT join a run. Reason: the front and back windows are far apart.
