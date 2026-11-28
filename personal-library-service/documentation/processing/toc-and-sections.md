# Table of contents and the section tree

The stages that turn the contents pages (or the outline, or the headings) into the chapters and sections of a book:
`TOC_PARSE` and `SECTION_MAP`, plus the two model decisions around them. Module `processing`. Where the contents
pages are found is in [toc-location.md](toc-location.md); the printed page labels they are mapped through are in
[printed-pages.md](printed-pages.md).

## Code locations

- Public API (package `processing`): `SectionService.tree(bookId)` and the value type `SectionTree` (`Section`, `Kind`,
  `PageBasis`, `KindBasis`, `Source`, `CharRange`, `ownRanges`). This is what chunking and the reader read.
- `processing/internal/`: `TocParseStage`, `SectionMapStage`, `SectionMapper` (pure placement logic), `SectionKinds`
  (the kind decision), `SectionKindHeuristic`, `TocPageDecision` (the contents-page tie-break, called by
  `TocLocateStage`), `PdfStructure` (outline and font-size headings), `Sections` (the `section` table),
  `StageResults` (stored model answers), `TocStubs` (offline answers of the three model files).
- `processing/web/SectionsController` - `GET /api/books/{id}/sections`.
- Prompt files: `prompts/processing/toc-parse.md` (generation, schema `prompts/schemas/toc-parse.json`),
  `processing/toc-page.md` and `processing/section-kind.md` (decisions).
- Tables (migration `V101_1__sections.sql`): `section`, `stage_model_result`, and `toc_location.decision_call_id`.
- Tests: `SectionMapperTest`, `SectionKindHeuristicTest`, `TocPageDecisionTest`, `TocParseStageIT`,
  `SectionTreeForTocAtBackIT`, `OutlineFallbackIT`, `AmbiguousTocPageDecisionIT`, `SectionKindDecisionIT`,
  `SectionKindThresholdIT`; `TocBooks` generates the PDFs.

## Flow

```
TOC_LOCATE ──► TOC_PARSE ──► SECTION_MAP
 (ambiguous?   (model: entries   (placement, tree, kinds)
  decision)     title/level/page)
```

1. `TOC_LOCATE` (see [toc-location.md](toc-location.md)). When the scorer is not decisive it asks the decision
   `processing/toc-page` (below) and stores the chosen run.
2. `TOC_PARSE` reads the located pages from `book_page_active` and asks the model (`processing/toc-parse`,
   generation) for the entries: title, level and the page **as printed**. It is `SKIPPED` when the location is the
   PDF outline (no model call) or when there are no contents pages or no text on them. It is also skipped by the engine
   for a book without a text layer. At most 40 contents pages are read.
3. `SECTION_MAP` builds the tree. The first strategy that yields a tree wins:
   1. the parsed entries, when at least 3 exist and at least half of them could be placed (`source TOC`);
   2. the PDF outline with at least 3 top-level entries (`OUTLINE`);
   3. headings recognised by font size, at least 3 (`HEADINGS`; only with a text layer);
   4. blocks of 20 pages named "Pages 1-20" (`SYNTHETIC`), so every book has boundaries.
   The tree replaces the previous one in the stage's final transaction.

## The decisions

| File | Question | Used for | Below threshold or unusable |
|---|---|---|---|
| `processing/toc-page` | per candidate page (at most 6): `isContents`, `continuesContents` (yes-no) | `TOC_LOCATE`, only when the scorer says `ambiguous` and the owner gave no pages and the outline is not used | the scorer's best run stays |
| `processing/section-kind` | per entry, one `choice` of CHAPTER, SECTION, PART, FRONT_MATTER, BACK_MATTER, APPENDIX | `SECTION_MAP`, for every tree except the synthetic one (TOC, outline and heading trees alike) | `SectionKindHeuristic` (keywords at top level, then the level), recorded as `kindBasis HEURISTIC` |

- The tie-break asks about the pages of the ranked candidates in rank order (the pages of the first candidate first).
  Accepted pages are those with an accepted `isContents`, plus accepted `continuesContents` pages that touch one.
  The run is the consecutive accepted pages of the first-ranked candidate that has any (extended to the candidate's end
  when the run reaches the last page that was asked about). With a brief and a detailed contents the scorer ranks the
  detailed one first, so it is the one that is parsed.
- The kind decision is one decision per book; the gateway may split a very long list into several vendor requests.
- Both decisions are online in both indexing modes ([../model/classification.md](../model/classification.md)).

## Not paying twice

`stage_model_result` holds, per book, stage and purpose, the model's answer and a hash of its input: the prompt file's
revision hash plus the text sent (contents text, candidate pages, entry list). The stage writes the answer through
`context.fenced` right after the call, before it completes. A run with the same hash (a retry, a crash after the call,
a stage run again) reuses the answer without a call; another prompt revision or other text calls again and replaces the
row. A stale execution cannot write (the fence) and calls `checkActive()` before every model call, so a duplicate
execution cannot make a second paid call after the lease is lost.

## Placing entries (`SectionMapper`)

Per entry, first that applies:

1. the page the entry already has (outline destination, heading scan): `PageBasis.OUTLINE`;
2. the printed page through the label map (`book_page_active.printed_label`): `LABEL`. The labels count as usable when
   at least 30 % of the pages have one. A label that occurs on several pages (numbering that restarts) resolves to the
   page that shows the title, else the first page not before the previous entry;
3. with no usable labels, the printed number plus **one offset** fitted from entries whose title is found at the top of
   a page (needs at least two supporting entries and a third of the entries that found a page): `OFFSET`. The offset is
   reported in the stage summary; it is not written into the page labels;
4. the title found at the top of a page between the pages of the entries around it: `HEADING`;
5. otherwise `UNRESOLVED`.

Placed pages must not go backwards: the longest non-decreasing run is kept and every other entry becomes unresolved
(one misread number must not displace the rest). An unresolved section is stored with no page and no character range:
the gap is explicit and nothing is guessed. Its text belongs to the section before it, which ends where the next
**resolved** section begins.

Heading refinement: the title is looked for as a heading line on its page (and, for printed pages, on the pages next to
it); the section starts at that character, otherwise at the start of the page. A short "Chapter 3" line right above the
heading belongs to it.

## The tree and its ranges

- `SectionTree.sections()` is flat, in document order, parents before children (`ordinal` from 0); `level` is the depth
  in the tree (the raw levels of the contents are normalised: a level that skips one still hangs under the nearest
  shallower entry).
- Character offsets are Unicode code points in the book text, end exclusive. A section ends where the next resolved
  section that is not inside it begins, never inside the contents pages when they lie after its start, and the last one
  ends with the book. A parent's range includes its children. `pdfPageEnd` is the page of the last character, so it
  can equal the start page of the next section.
- Pages before the first section and the contents pages are in no section.
- **`SectionTree.ownRanges(section)`** is the text that belongs to a section itself: its range minus its resolved
  children. Chunking along the tree reads these ranges, so each character of a resolved section belongs to exactly one
  chunking unit (a leaf's own range is its whole range; a chapter's text before its first section is its own range).
- `printedPageLabel` is the page the contents names; for an outline or heading section it is the label of its first
  page. `GET /api/books/{id}/sections` returns the same fields; `source` is null and `sections` empty until the stage ran.

## Rules

- `SECTION_MAP` MUST NOT guess a page: an entry that no rule places is `UNRESOLVED`. Reason: citations quote the page.
- The kind of a section MUST come from the decision or the heuristic, never from `TOC_PARSE`. Reason: parsing extracts
  title, level and page only; kind is a classification.
- A model call of these stages MUST be preceded by a `StageResults` lookup and followed by a fenced save. Reason: a
  repeated run must not pay again.
- The tie-break MUST NOT run when the owner supplied pages or the outline is used. Reason: the owner's details are used
  as given and no model is asked to find the contents.
- A new strategy for building a tree MUST end in `SectionMapper.map` (or produce the same `Sections.Row` list) and
  keep the unresolved-gap rule.

## How to add a section source

Return a list of `SectionMapper.Entry` (title, level, optional printed label, optional PDF page) from another place in
`SectionMapStage.runOnline`, before the synthetic fallback, and add the `SectionTree.Source` value (it is stored as text
and checked by the `section.source` constraint, so a new value needs a migration).
