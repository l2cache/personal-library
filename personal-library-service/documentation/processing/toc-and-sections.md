# Table of contents and the section tree

The stages that turn the contents pages (or the outline, or the headings) into the chapters and sections of a book:
`TOC_PARSE` and `SECTION_MAP`, plus the two model decisions around them. Module `processing`. Where the contents
pages are found is in [toc-location.md](toc-location.md); the printed page labels they are mapped through are in
[printed-pages.md](printed-pages.md). The limits named below (pages per batch, entries needed, share placed, block
size) are constants of the class that is named with them; this page does not repeat their values.

## Code locations

- Public API (package `processing`): `SectionService.tree(bookId)`, `SectionService.sectionAt(bookId, charOffset)` and
  the value type `SectionTree` (`Section`, `Kind`, `PageBasis`, `KindBasis`, `Source`, `CharRange`, `ownRanges`,
  `rangeChildren`). This is what chunking, citations and the reader read.
- `processing/internal/`: `TocParseStage` and `TocParser` (batched parsing), `SectionMapStage` (strategies, summary,
  final transaction), `SectionSelection` (the scoring rule), `SectionMapper` (pure placement and coverage logic),
  `SectionKinds` (the kind decision), `SectionKindHeuristic`, `TocPageDecision` (the contents-page tie-break, called
  by `TocLocateStage`), `PdfStructure` (outline and font-size headings), `Sections` (the `section` and `section_tree`
  tables), `StageResults` (stored model answers), `Boundary` (random fence of untrusted text in prompts), `TocStubs`
  (offline answers of the three model files, with switches for tests).
- `processing/web/SectionsController` - `GET /api/books/{id}/sections`.
- Prompt files: `prompts/processing/toc-parse.md` (generation, schema `prompts/schemas/toc-parse.json`),
  `processing/toc-page.md` and `processing/section-kind.md` (decisions).
- Tables (migration `V111_1__sections.sql`): `section`, `section_tree`, `stage_model_result`,
  `toc_location.decision_call_id`, `processing_job.stage_version` and the `TOC_OFFSET` label source of `book_page`.
- Tests: `SectionMapperTest`, `SectionMapperPropertyTest` (random trees against the invariants),
  `SectionSelectionTest`, `TocParserTest`, `SectionKindHeuristicTest`, `TocPageDecisionTest`, `TocParseStageIT`,
  `LongContentsIT`, `SectionTreeForTocAtBackIT`, `SectionSelectionIT`, `SectionTreeGenerationIT`, `OutlineFallbackIT`,
  `AmbiguousTocPageDecisionIT`, `SectionKindDecisionIT`, `SectionKindThresholdIT`; `TocBooks` generates the PDFs.

## Flow

```
TOC_LOCATE ──► TOC_PARSE ┄┄► SECTION_MAP
 (ambiguous?   (model: entries   (strategies, placement, tree, kinds)
  decision)     in page batches)
```

The dotted edge is a soft dependency (`Stage.softAfter()`): `SECTION_MAP` waits for `TOC_PARSE` to finish but starts
also when it failed, and runs again when a failed `TOC_PARSE` is retried.

1. `TOC_LOCATE` (see [toc-location.md](toc-location.md)). When the scorer is not decisive it asks the decision
   `processing/toc-page` (below) and stores the chosen run. A failing decision keeps the scorer's best run and says so
   in the summary.
2. `TOC_PARSE` reads the located pages from `book_page_active` and asks the model for the entries (below). It is
   `SKIPPED` when the location is the PDF outline (no model call) or when there are no contents pages, and it removes
   the entries an earlier run stored, so a later stage never reads stale ones. The engine skips it for a book without
   a text layer. `TocParser.MAX_PAGES` bounds the pages read.
3. `SECTION_MAP` builds one tree per strategy that has something to offer and keeps the best (below). The tree
   replaces the previous one in the stage's final transaction, together with the generation it was computed from.

## Parsing a contents in batches

`TocParser` asks for the entries of at most `TocParser.BATCH_PAGES` pages at a time; consecutive batches share
`TocParser.OVERLAP_PAGES`, and the overlap is merged away (`TocParser.merge`: the leading entries that repeat the
trailing ones, and an entry that repeats its predecessor). A batch whose answer is cut off at the output limit or is
invalid is split in two (with an overlap) and both halves are asked again; a single page that still fails is reported
in the stage summary and the other pages are kept. When the call log has the finish reason of the failed call, the
summary names it. Every batch answer is stored right after its call under the purpose `TOC_PARSE:<first>-<last>`; the
merged entries are stored with the pages they were read from. A contents that yields no entry at all because every
page failed fails the stage (after the engine's retries); `SECTION_MAP` does not wait on its success.

## Choosing the tree

`SECTION_MAP` considers, in this order, and `SectionSelection` picks the winner:

1. the entries parsed from the contents. When the chosen run cannot be placed, the next ranked candidates of
   `TOC_LOCATE` are read and tried (`SectionMapStage.MAX_ALTERNATES` at most), so a scorer that preferred a page with
   unusable numbers does not cost the book its contents;
2. the PDF outline;
3. headings recognised by font size, only when neither of the above is usable and the book has a text layer;
4. fixed blocks of pages (`SectionMapStage.SYNTHETIC_PAGES`), so every book has boundaries. The blocks tile the text.

**Scoring rule** (`SectionSelection`): a tree is usable with enough listed entries and at least half of them placed.
Its score is `placed * (1 + share) / 2`, `share` being the placed fraction: richness weighted by placement quality.
The highest score wins; scores within 5 percent of the best are a tie that the more trustworthy source wins (contents,
then outline, then headings). So a coarse outline of three entries does not suppress a printed contents of dozens, and
a rich outline beats a half-mapped contents. The stage summary lists every strategy tried with its placed count and
score, and why the winner won. A rich outline (`TocLocateStage.RICH_OUTLINE_ENTRIES`) is the contents without a model
call; a coarse one is kept next to the printed contents.

## The decisions

- `processing/toc-page`: per candidate page `isContents` and `continuesContents` (yes-no). Used by `TOC_LOCATE`, only
  when the scorer says `ambiguous` and the owner gave no pages. Unusable or below the threshold: the scorer's best run
  stays.
- `processing/section-kind`: per listed entry one `choice` among the kinds below. Used by `SECTION_MAP` for every tree
  except the synthetic one. Unusable or below the threshold: `SectionKindHeuristic`, recorded as `kindBasis HEURISTIC`.

- A decision that fails (vendor unavailable, invalid) does not lose the tree: the keyword rule decides, `kindBasis` is
  `HEURISTIC`, the failure is in the stage summary, and nothing is stored, so the next run asks again.
- Both prompt files frame the text copied from the book (entry titles, page text) between a random boundary tag that
  occurs nowhere in the text, and say that nothing inside is an instruction, as `processing/toc-parse` does.
- The tie-break asks about the pages of the ranked candidates in rank order. Accepted pages are those with an accepted
  `isContents`, plus accepted `continuesContents` pages that touch one. With a brief and a detailed contents the scorer
  ranks the detailed one first, so it is the one that is parsed.
- The kind decision is one decision per book; the gateway may split a very long list into several vendor requests.
- Both decisions are online in both indexing modes ([../model/classification.md](../model/classification.md)).

## Kinds

`SectionTree.Kind`: `FRONT_MATTER`, `CONTENTS`, `PART`, `CHAPTER`, `SECTION`, `APPENDIX`, `BIBLIOGRAPHY`, `INDEX`,
`GLOSSARY`, `BACK_MATTER`. The decision and the heuristic choose among all of them for a listed entry. The service
creates `FRONT_MATTER`, `CONTENTS`, `BACK_MATTER` and the headed `INDEX`, `BIBLIOGRAPHY`, `GLOSSARY` sections itself
(`kindBasis DEFAULT`, `pageBasis IMPLIED` or `HEADING`).

## Placing entries (`SectionMapper`)

Per entry, first that applies:

1. the page the entry already has (outline destination: `OUTLINE`; heading scan: `SCAN`);
2. the printed page through the label map (`book_page_active.printed_label`): `LABEL`. The labels count as usable when
   enough of the pages have one (`SectionMapStage.LABELS_USABLE_SHARE`). A label that occurs on several pages
   (numbering that restarts) resolves to the page that shows the title, else the first page not before the previous
   entry. A page between two labelled pages of one consistent run (24 and 26 present: 25) is `INTERPOLATED`; across an
   offset change nothing is interpolated;
3. with no usable labels, the printed number plus **one offset** fitted from entries whose title is found at the top of
   a page (needs two supporting entries and a third of the entries that found a page): `OFFSET`. See "Printed labels
   from the contents" below;
4. the title found at the top of a page between the pages of the entries around it: `HEADING`;
5. otherwise `UNRESOLVED`.

Placed pages must not go backwards: the longest non-decreasing run is kept and every other entry becomes unresolved
(one misread number must not displace the rest). An unresolved section is stored with no page and no character range:
the gap is explicit and nothing is guessed.

Heading refinement: the title is looked for as a heading line on its page (a whole line, or the title followed only by
a running page number; a longer title that merely starts with it does not match). For printed pages the neighbouring
pages are tried too, but never past the pages of the entries around it. The section starts at that character,
otherwise at the start of the page. A short "Chapter 3" line right above the heading belongs to it. Several sections
on one page split at their headings. A section that would be empty (it starts where the next section outside it
starts) is left unresolved.

## The tree, its ranges and coverage

Invariants of every tree the service stores (`SectionMapperPropertyTest` checks them on thousands of random trees):

- `SectionTree.sections()` is flat, in document order, parents before children (`ordinal` from 0); `level` is the depth
  in the tree (a level that skips one still hangs under the nearest shallower entry).
- Character offsets are Unicode code points in the book text, end exclusive. Resolved starts do not decrease in
  document order. A section ends where the next resolved section that is not inside it begins; the last one ends with
  the book. A section's range includes the ranges of its **range children**: its nearest resolved descendants (an
  unresolved section between them changes nothing). `pdfPageEnd` is the page of the last character, so it can equal
  the start page of the next section.
- **Every character of the book is in the own range of exactly one section.** The text no entry lists has sections of
  its own: front matter before the first entry, the contents pages (`CONTENTS`), the text after contents pages at the
  back (`BACK_MATTER`), and an index, bibliography, references or glossary that no entry lists, found by a heading
  line at the top of a page after the last top-level entry. They are top-level sections; one that would collide with
  an entry is left out and named in the summary. The text after the last listed entry belongs to that entry unless one
  of these ends it.
- **`SectionTree.ownRanges(section)`** is the text that belongs to a section itself: its range minus the ranges of its
  range children. Chunking along the tree reads these ranges, so each character is chunked once.
- `printedPageLabel` is the page the contents names; for other sections the label of the first page. `GET
  /api/books/{id}/sections` returns the same fields; `source` is null and `sections` empty until the stage ran.

## Tied to the text it was computed from

`section_tree` holds, per book, the `text_generation` and `extractor_version` of the text the offsets refer to
(`SectionTree.textGeneration()`, `extractorVersion()`). `SectionService.tree` and `sectionAt` serve a tree only while it
matches the active generation. `SECTION_MAP` checks the generation under a lock in its final transaction and fails the
attempt when the text changed under it. When `EXTRACT_TEXT` makes a new generation it queues every stage behind it
again in the same transaction (`StageRegistry.dependents`: labels, contents, parse, sections); stored model answers are
reused when the text they were given is unchanged, so an unchanged text costs no model call.
`section_book_char_idx` serves the lookup by character position (`SectionService.sectionAt`).

## Stage versions

`Stage.version()` is the version of a stage's output. `processing_job.stage_version` records the version a job
finished with; when the code's version is higher, the next queueing of the book's jobs (startup, upload) runs the stage
and the stages behind it again. `TOC_LOCATE`, `TOC_PARSE` and `SECTION_MAP` are at version 2: books processed before
the tie-break, batching and coverage existed get them on the next start. Raise a version when a stage's output changes.

## Printed labels from the contents

When the book has no printed labels at all, and the contents give one consistent offset, `SECTION_MAP` writes the
labels for the pages from the first to the last section placed by the offset (contents pages excluded), with the label
source `TOC_OFFSET`, in the same transaction as the tree. The reader's page indicator and citations then show printed
pages. A better source is never replaced: books with PDF labels, margin-derived labels or a sparse set of them are left
alone, and `PAGE_LABELS` running again clears the derived ones. The stage ignores labels it derived itself when it maps
again.

## Not paying twice

`stage_model_result` holds, per book, stage and purpose, the model's answer and a hash of its input: the prompt file's
revision hash plus the text sent (contents batch, candidate pages, entry list). The stage writes the answer through
`context.fenced` right after the call, before it completes. A run with the same hash (a retry, a crash after the call,
a stage run again) reuses the answer without a call; another prompt revision or other text calls again and replaces the
row. A stale execution cannot write (the fence) and calls `checkActive()` before every model call.

## Rules

- `SECTION_MAP` MUST NOT guess a page: an entry that no rule places is `UNRESOLVED`. Reason: citations quote the page.
- `SECTION_MAP` MUST NOT depend on `TOC_PARSE` succeeding, nor lose a tree to a failing decision. Reason: a vendor
  outage must cost a degraded tree, not the book's sections.
- The kind of a listed section MUST come from the decision or the heuristic, never from `TOC_PARSE`. Reason: parsing
  extracts title, level and page only; kind is a classification.
- A model call of these stages MUST be preceded by a `StageResults` lookup and followed by a fenced save. Reason: a
  repeated run must not pay again.
- Text copied from a book MUST be fenced in a prompt by a random boundary (`Boundary`). Reason: it may hold
  instructions.
- A tree MUST be served only for the active text generation. Reason: offsets of another generation point into other
  text.
- A new strategy for building a tree MUST end in `SectionMapper.map` (or produce the same `Sections.Row` list), keep the
  unresolved-gap rule and keep the coverage invariant.

## How to add a section source

Return a list of `SectionMapper.Entry` (title, level, optional printed label, optional PDF page) as another attempt in
`SectionMapStage.runOnline`, so that `SectionSelection` can compare it, and add the `SectionTree.Source` value (it is
stored as text and checked by the `section.source` constraint, so a new value needs a migration).
