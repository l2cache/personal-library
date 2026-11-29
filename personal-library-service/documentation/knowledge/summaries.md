# SUMMARIZE stage: section, chapter and book summaries

The indexing stage that writes a summary of every leaf section with enough text, of every chapter that has subsections and
of the whole book, each with the chunks it rests on. The `SUMMARIZE` intent of a question reads them
([../conversation/intents.md](../conversation/intents.md)). Module `knowledge` (`knowledge/internal/SummarizeStage`); the
stage contract is in [../processing/pipeline-and-jobs.md](../processing/pipeline-and-jobs.md).

## Code locations

- `knowledge/internal/SummarizeStage` (the stage), `SummaryPlan` (which sections are units; pure, no database, no model),
  `SummaryRules` (limits), `SummaryStubs` (offline answers and test switches).
- `knowledge/SectionSummaries` (public port: `select` for a book or a section, `hasBookSummary`), table `section_summary`
  (migration `V118_1__summaries_and_intents.sql`).
- `processing/BookIndex.chunksOfSections` and `chunkGeneration` (the text of the chunks without their overlap).
- Prompts `prompts/knowledge/summarize-section` (generation, anthropic `claude-haiku-5-5`, effort low) and
  `summarize-book` (anthropic `claude-sonnet-5-5`, effort low); schema `prompts/schemas/summarize.json`
  (`{summary, supports[]}`).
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

Only rows of the book's current text generation are served. For the whole book: the `BOOK` row and the top rows. For a
section: its own row; when it has none (a chapter whose subsections were summarised, a section inside a leaf), the
largest summarised units inside its range, at most 40. A reader never gets a summary of a text that is no longer the
book's.

## Cost for a book

The calls per book are `leaf units + chapter units + 1`, every one of them one request. Input sizes are bounded by the
rules above: a leaf call is at most about 6,000 tokens in, a chapter call about 13,000, the book call about 17,000; leaf and
chapter calls run on the cheap model, the book call on the stronger one. A book is summarised once; a changed book pays
again only for what changed.

## Limits and failure

- `MAX_SUMMARY_CHARS` (4,000) cuts a summary the model made too long; a summary that is empty or an answer that violates
  the schema fails the call (`MODEL_OUTPUT_INVALID`) and the stage retries like every stage.
- A vendor failure fails or retries the job; nothing is stored for a unit whose call failed, and the book row is only
  written after the chapters, so a half-summarised book never shows a book summary.
- Every call is in the call log with purpose `SUMMARIZE_SECTION` or `SUMMARIZE_BOOK` and the book.

## Stub vendor

`SummaryStubs` answers a summary of the first words of the text (or of the parts) and names the first chunk labels as its
support; `SummaryStubs.Controls` counts the requests (`sectionRequests`, `bookRequests`) and `fail` makes the vendor
refuse. The counters are global within a test fork: a test resets them in `@AfterEach`.

## How to change it

- A new limit goes into `SummaryRules`; a change of the prompts or rules that changes what a summary says bumps
  `SummaryRules.STAGE_VERSION` (the stage then runs again for every book, and the hash makes every summary new).
- A change that only moves where a unit is (a different section tree of the same text) costs no model call.
