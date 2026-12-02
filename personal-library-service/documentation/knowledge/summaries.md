# SUMMARIZE stage: section, chapter and book summaries

The indexing stage that writes a summary of every leaf section with enough text, of every chapter that has subsections and
of the whole book, each with the chunks it rests on. The `SUMMARIZE` intent of a question reads them
([../conversation/intents.md](../conversation/intents.md)); the owner reads them through the API below, with no model call. Module `knowledge` (`knowledge/internal/SummarizeStage`); the
stage contract is in [../processing/pipeline-and-jobs.md](../processing/pipeline-and-jobs.md).

## Code locations

- `knowledge/internal/SummarizeStage` (the stage), `SummaryPlan` (which sections are units; pure, no database, no model),
  `SummaryRules` (limits), `SummaryStubs` (offline answers and test switches).
- `knowledge/SectionSummaries` (public port: `select` for a book or a section, `hasBookSummary`), table `section_summary`
  (migrations `V118_1__summaries_and_intents.sql`, and `V118_2__summary_gaps.sql` for `summary_gap`).
- `processing/BookIndex.chunksOfSections` and `chunkGeneration` (the text of the chunks without their overlap).
- Prompts `prompts/knowledge/summarize-section` (generation, anthropic `claude-haiku-5-5`, effort low) and
  `summarize-book` (anthropic `claude-sonnet-5-5`, effort low); schema `prompts/schemas/summarize.json`
  (`{summary, supports[]}`). A summary does not open with a remark about the passages or summaries it was made from: the prompts forbid it (version 2) and `shared/SummaryPreamble.strip` drops such a clause from what the stage stores and from what `SectionSummaries` reads (see [../conversation/intents.md](../conversation/intents.md), SUMMARIZE).
- `knowledge/BookSummaries` (the reading view) and `knowledge/web/SummariesController`; test `BookSummariesIT`.
- Tests: `SummaryPlanTest`, `SummarizeStageIT` (sync and batch mode, reuse, a changed section, failure, a book without
  enough text).

## What is a unit (`SummaryPlan`)

Only the book's own text counts: parts, chapters, sections and appendices; never contents, index, bibliography, glossary,
front or back matter, publisher matter.

- A **leaf unit** is such a section with no such section below it and at least `MIN_LEAF_CHARS` (2,000) characters of
  chunk text. A smaller leaf is not summarised on its own; its text goes to the chapter above.
- A **chapter unit** is the outermost section that is not a part and has such sections below it. It is summarised from the
  summaries of its leaf units plus the text of the sections in between and of the small leaves (cut to `CHAPTER_OWN_CHARS`,
  8,000).
- A part is never summarised itself; its chapters are its content. A leaf unit that is not inside a chapter unit is *top*
  as well (a chapter without subsections).
- The **book** is summarised from the summaries of the top units.

A book with no unit finishes `SKIPPED` ("No section has enough text to summarise"); a book without a section tree of its
current text, too.

## Flow

1. **Leaf wave.** One call per leaf unit (`knowledge/summarize-section`): the chunks of the unit (`LEAF_INPUT_CHARS`,
   24,000 characters; a longer section is sampled evenly and the row records how many chunks the model saw,
   `chunks_given` of `chunks_total`). The model answers a summary (about 180 words) and the labels of the chunks it rests
   on; labels that are not in the request are dropped and at most `MAX_SUPPORTS` (12) chunks are kept. An answer whose
   labels are all unusable is stored with no support; the reader then reads a sample of the part instead
   ([../conversation/intents.md](../conversation/intents.md)).
2. **Chapter wave.** One call per chapter unit (about 260 words) from the leaf summaries (`PART_CHARS` each, 1,500, and
   `PARTS_TOTAL_CHARS` together) and the chapter's own text. The supports of a chapter are the chunks of its own text and (`SUPPORTS_PER_PART`, 2 each) those its leaf summaries rest on, so all lie in the chapter.
3. **Book.** One call (`knowledge/summarize-book`, about 350 words) from the summaries of the top units.
4. Every summary row is written in the transaction of the call that made it and carries the `llm_call` id and the model; at
   the end, rows that no unit uses any more are deleted in the same completion that marks the job done.

**Batch mode.** The leaf units that have no summary yet go into one vendor batch; when they are all there, the chapter
units go into the next; the book's call is one online call. This fits the engine's three batch rounds
(`batchMaxRounds`). A book whose text changed while a batch was awaited waits and asks again in a batch; it never makes
batchable calls online on its own.

**Reuse.** A summary is stored with `input_hash`: the hash of everything its call was given (prompt version, stage
version, titles, the hashes of the chunk texts or of the summaries below). A run that repeats, and a run after the chunks
were made again without a change of text, asks no model: the stored row is found by its hash and bound to the section as it
is now (new section id, offsets, generation). A changed section asks again for itself, and the chapter and book above it
because their inputs changed; the other sections are reused. The result line of the job reads "N sections, M chapters and
the book summarised; K model calls, R summaries reused".

**Enrichment.** `Stage.enrichment()` is true: the stage does not take part in the indexing status of the book, so a book is
`READY` for questions without it. It runs after `CHUNK` only; it does not wait for embeddings or classification, and a
re-run of those does not queue it again. `proceedsWhileOwnerDecides` is true (it needs text and chunks, not embeddings).

## Gaps: a unit the model could not summarise

A leaf or chapter whose call gives no usable summary (an empty or invalid answer, a refusal; `MAX_ATTEMPTS`, 2, calls per unit
and run) is a **gap**, not a failure of the stage: the stage records it in `summary_gap` (title, range, reason, the input hash) and
goes on.

- The chapter above is written from the summaries it has and the text of the gap (its chunks join the chapter's own text, within
  `CHAPTER_OWN_CHARS`); the book likewise (an excerpt of the unit stands in for a missing top summary). Both therefore exist and
  can name chunks of the gap among their support.
- The stage ends `DONE`; its result line says "N of M parts could not be summarised (titles)". `SectionSummaries.gaps` lists
  them with their reasons for readers.
- A later run asks for the gaps again (the attempts are reset when a run ends) and reuses everything else; the chapter and book
  above a filled gap are written again because their input changed. A gap row goes when its unit has a summary, is no longer a
  unit, or its text changed: at the end of every run the rows of all sections that are not a gap of this run are deleted, also those of
  a section that is no unit any more although the text did not change.
- In batch mode an answered but unusable request and a request the vendor errored both count as an attempt of the unit; after
  `MAX_ATTEMPTS` it is a gap and the rounds go on without it. A request that was not answered at all (expired, canceled) is asked
  again by the next round; when the rounds are used up the owner decides, as for every batch stage.
- A gap's `reason` never holds vendor text: an online failure stores "The model call failed (<code>)", a batch error "The vendor
  reported an error for the request".
- The book's own call has no gap: its failure fails the stage. A vendor that is down (the stage waits) and a rejected key (the
  stage fails) are not gaps.
- A section with a gap is read by the summary intent from a sample of its passages ([../conversation/intents.md](../conversation/intents.md)).

## `section_summary`

| Column | Meaning |
|---|---|
| `level` | `LEAF`, `CHAPTER` or `BOOK`; a book has exactly one `BOOK` row (partial unique index) |
| `top` | the outermost summarised unit of its branch |
| `section_id`, `ordinal`, `title`, `heading_path`, `char_start`, `char_end` | the unit; no foreign key: sections are replaced when the tree is rebuilt, and a summary whose input did not change is bound to the new section. Offsets are characters of the book text (0-based, end exclusive) of `text_generation` |
| `summary`, `supporting_chunk_ids` | the text and the chunks it rests on (no foreign key: chunk ids live as long as the chunk's text) |
| `chunks_given`, `chunks_total` | how much of the unit the model saw |
| `input_hash`, `llm_call_id`, `model` | reuse key, the call, the model that answered |

## Reading (`SectionSummaries.select`)

Only rows of the book's current text generation are served. For the whole book: the `BOOK` row and the top rows, at most `MAX_SELECTED` (40): the book's own, then the chapters, then leaf sections, in reading order; chapters or leaves that do not all fit are spread evenly (`SectionSummaries.capped`), so a 60-chapter book gives every other chapter and a flat outline with hundreds of leaves gives a sample. `SectionSummaries.selection` also returns how many were stored (`Selection.total`). For a
section: its own row; when it has none (a chapter whose subsections were summarised, a section inside a leaf), the
largest summarised units inside its range, at most 40 (spread evenly when there are more). A reader never gets a summary of a text that is no longer the
book's.

## Reading API (`BookSummaries`)

No model is asked. Two endpoints, 404 `BOOK_NOT_FOUND` for an unknown book:

- `GET /api/books/{id}/summaries`: the **overview**. `state` and `detail` say what the stage did for the book (`NOT_RUN`: no
  job, the book predates the stage; `QUEUED`; `RUNNING`, also while a batch is awaited; `DONE` with the result line;
  `SKIPPED` with the reason; `FAILED` with the error; `waiting` is true while the stage waits for a vendor batch or the owner's
  decision, so a client polls slowly), so a page can explain an absence. `book` is the summary of the whole
  book with its supports. `nodes` are the sections of the current section tree that hold the book's own text (part, chapter,
  section, appendix), in reading order, with `parentId` the nearest listed section above, `depth` and the PDF pages it spans (`pdfPage`, `pdfPageEnd`). A node says how it stands
  (`coverage`): `SUMMARIZED` (own summary: level, word count, `sampled` with `chunksGiven` of `chunksTotal`, `supportCount`),
  `GAP` (the model gave none, `gapReason`), `PART` (never summarised itself), `FOLDED` (too small for its own summary, read in
  the chapter above's) or `NONE`. Gaps and summaries whose section is not in the tree now (the tree was rebuilt and the
  stage has not run again) are reported as `strayGaps` and `unplacedSummaries`, never listed as nodes.
- `GET /api/books/{id}/summaries/sections/{sectionId}?subtree=true`: the **branch**: the texts of the summaries of the section
  and, unless `subtree=false`, of the sections below it (404 `SECTION_NOT_FOUND` when the section is not in the tree now), each
  with its `supports`: the passages it rests on that still exist, as `pdfPage` and a `readerPath` that opens the reader at the
  passage with it marked (the same route as other reader links; `hl`/`gen` are code points of the text generation).

Rules:

- The overview carries no section text, so its size grows with the number of sections (about 340 bytes each; 700 sections
  measured 236 KB) and not with the text; it lists at most `BookSummaries.MAX_NODES` (2,000) nodes and says `nodesTruncated`.
  A branch has at most `MAX_BRANCH` (200) sections and says `truncated`; one chapter of six sections is about 14 KB.
- Summaries are read as `SectionSummaries` reads them: only the book's current text generation, through
  `SummaryPreamble.strip`. A support whose chunk is gone, or whose stored id cannot be read, is left out and the summary is still served.

## Cost for a book

The calls per book are `leaf units + chapter units + 1`, every one of them one request. Input sizes are bounded by the
rules above: a leaf call is at most about 6,000 tokens in, a chapter call about 13,000, the book call about 17,000; leaf and
chapter calls run on the cheap model, the book call on the stronger one. A book is summarised once; a changed book pays
again only for what changed.

## Limits and failure

- `MAX_SUMMARY_CHARS` (4,000) cuts a summary the model made too long; a summary that is empty or an answer that violates
  the schema fails the call (`MODEL_OUTPUT_INVALID`) and the stage retries like every stage.
- A vendor outage makes the job wait and a rejected key fails it; the book row is only written after the chapters. A unit the
  model cannot summarise is a gap (above), not a failure.
- Every call is in the call log with purpose `SUMMARIZE_SECTION` or `SUMMARIZE_BOOK` and the book.

## Stub vendor

`SummaryStubs` answers a summary of the first words of the text (or of the parts) and names the first chunk labels as its
support; `SummaryStubs.Controls` counts the requests (`sectionRequests`, `bookRequests`) and `fail` makes the vendor
refuse and `emptyFor` gives one section an answer without a summary. The counters are global within a test fork: a test resets them in `@AfterEach`.

## How to change it

- A new limit goes into `SummaryRules`; a change of the prompts or rules that changes what a summary says bumps
  `SummaryRules.STAGE_VERSION` (the stage then runs again for every book, and the hash makes every summary new).
- A change that only moves where a unit is (a different section tree of the same text) costs no model call.
