# Chunking

How the text of a book is cut into passages (chunks) along its section tree, what a chunk records, how chunks are
replaced when the text or the tree changes, and the sizes that govern it. Module `processing`, stage `CHUNK`. Embedding
the chunks is in [embedding-spaces.md](embedding-spaces.md); the section tree they follow is in
[toc-and-sections.md](toc-and-sections.md).

## Code locations

- `processing/internal/ChunkStage` - the stage; `SectionBoundedChunker` - the pure chunker (`plan(tree, source, pages,
  config)`); `PlannedChunk`; `PageSpans` (page and printed label at a character); `BookTexts` (page rows to text);
  `Chunks` (SQL: replace a book's chunks); `TokenEstimator`; `IndexingProperties` (the one place for all sizes).
- Tables `chunk` and `chunk_set` (migration `V112_1__chunks_and_embeddings.sql`).
- Tests: `SectionBoundedChunkerTest` (tiling, no crossing, budget, skipped kinds), `TokenEstimatorTest`,
  `SyncIndexingIT` (stage run, reuse, settings change).

## The chunk

A chunk is a run of text inside **one** section's own text. It records:

| Field | Meaning |
|---|---|
| `section_id`, `section_kind`, `section_title`, `heading_path` | The section it belongs to and the path from the root ("Part › Chapter › Section"); kept with the chunk so a result is explained without the section row. `section_id` has no foreign key: the sections of a book are replaced when its tree is rebuilt, and the chunk is bound to the new section by the next `CHUNK` run |
| `char_start`, `core_start`, `char_end` | Unicode code point offsets in the book text of the set's generation, end exclusive. `core_start..char_end` is the chunk's own text; `char_start..core_start` is the **overlap**, a repeat of the end of the previous chunk of the same text |
| `page_start`, `page_end`, `label_start`, `label_end` | PDF pages (1-based) of the first and last content character and their printed labels (null when the page has none) |
| `token_count`, `text`, `text_hash` | Estimated tokens, the text, and the SHA-256 of the text |

`chunk_set` holds one row per book: the text generation and the section tree (`section_tree.built_at`) the chunks were
cut from, the settings fingerprint, the counts, and when it was built.

## Rules

1. The own ranges of a section (`SectionTree.ownRanges`: its range minus its children) are cut separately. **Every
   character of an own range is in exactly one chunk core** (apart from white space at the ends); overlap is an explicit
   prefix of the next chunk, never part of a core. Cores never overlap.
2. **A chunk never crosses a section boundary**, and the overlap is taken only from the same own range, so a chunk
   never contains text of another section.
3. Boundaries fall at paragraph and sentence ends. A chunk is closed at a paragraph end once it holds 80 % of the target,
   or at a sentence end once it holds the target; a sentence longer than the maximum is cut at word boundaries. A last
   chunk shorter than the minimum is joined to the one before it only when the two together stay within the maximum.
   The maximum holds for every script: a text without spaces or sentence ends is cut at word boundaries
   (`BreakIterator`), and a "word" that is longer than the target by itself (a dot leader, a symbol run, CJK without
   punctuation) is cut by estimated tokens.
4. **Page furniture** (`PageFurniture`): the first and last two lines of a page with at least four lines, when the first or
   last word of the line is the page's printed label (running header "Summary 69", footer "69 Chapter 4"), are not part of
   the chunk text. Offsets still refer to the full book text, so citations and spans stay exact; a chunk made only of
   furniture is dropped. Chunking `VERSION` is 2.
5. Sizes are token budgets measured with `TokenEstimator`, a deterministic estimate (runs of Latin letters or digits cost one
   token per four characters, other alphabets two characters per token, Thai and similar scripts and CJK one per character,
   other visible characters one). It is not the vendor's count: the
   live test compares both. Settings (`personal-library.indexing`): `chunk-target-tokens` 700, `chunk-max-tokens` 900,
   `chunk-min-tokens` 80, `overlap-fraction` 0.15 (of the target, in whole sentences).
5. A chunk of a descendant is not part of its parent's chunks; the scope "chapter or section" of a search is the section's
   whole character range (`SectionTree.Section.charStart/charEnd`), which includes all descendants, applied to the
   chunks' `core_start` ([../retrieval/passage-search.md](../retrieval/passage-search.md)).

## Kinds

| Kind | Chunks | Why |
|---|---|---|
| CHAPTER, SECTION, PART, APPENDIX | yes | The body of the book |
| FRONT_MATTER, BACK_MATTER, GLOSSARY | yes, marked with their kind | Prefaces, acknowledgements and glossaries answer real questions ("what does the author say about reading this book", "what does X mean"); the kind is on every chunk so a search can leave them out |
| PUBLISHER_MATTER | yes, marked with its kind, left out of a search by default | Copyright and credits, dedication, "other books you may enjoy", about the author or reviewers: boilerplate that matches queries about books and authors by accident (a book's advertisement of other titles ranked second for a question about domain-specific languages). Retrievable on request (`includePublisherMatter`) or when the scope is such a section |
| BIBLIOGRAPHY | yes, kept separately addressable (excluded from a search unless asked for) | Citations are evidence of who the author read, but they are noise as answers; `SearchOptions.kinds` includes them on request |
| CONTENTS, INDEX | no | They repeat the book's own headings and terms and match every question badly; the summary of the stage counts them as "left out" |
| A section with no text of its own (`SHARED` start, empty range) | no chunks, but stays addressable | It is still a section of the tree; a search scoped to its parent includes whatever its descendants hold |

## Binding to the text and the tree; atomic replacement

A set of chunks is bound to the text generation and the tree (`built_at`) it was cut from:

- `CHUNK` runs after `SECTION_MAP` and is a soft dependent of it: whenever the tree is rebuilt (also when `EXTRACT_TEXT`
  produced a new generation, which queues everything behind it) it runs again. It refuses to write when the text
  generation or `built_at` changed while it ran (the attempt fails and is retried).
- **Atomic replacement.** All writes of a run happen in the stage's final `complete` transaction: chunks matched by text
  hash keep their id (updated in place with the new section, offsets, pages), chunks that nothing matches are deleted
  (their embeddings cascade), the others are inserted, `chunk_set` and the readiness counters are updated. A reader sees
  the old set or the new one, never a mixture. The `(book_id, ordinal)` unique constraint is deferred for this.
- **Reuse.** Because a chunk keeps its id while its text is the same, an unchanged text costs **no** embedding request: a
  new tree over the same text, a soft+hard rerun of `SECTION_MAP`, or a change that moves a boundary by a few
  characters re-embeds only the chunks whose text changed. The stage summary says how many were kept, new and removed.
- **Settings.** `chunk_set.fingerprint` is built from the sizes and `SectionBoundedChunker.VERSION`.
  `ChunkStage.outdated` is true when it differs from the current settings, so a changed size or a new chunker version
  re-chunks every book at the next start (`JobEngine.enqueue`), and a book that was not changed costs nothing.

## Readiness

A book is ready for questions in an embedding space only when every one of its chunks is embedded there
([embedding-spaces.md](embedding-spaces.md)). A new chunk set is therefore never "ready" before `EMBED` finished; the
old readiness is cleared in the same transaction when new chunks lack their vector.

## Measured on real books

With the default sizes (stub model decisions, so the section kinds are the heuristic's): the three owner books of 74, 276
and 348 pages give 70, 269 and 284 chunks (623 in all), 42,140 / 116,617 / 147,382 estimated tokens (306,139 in all,
about 550 per page; largest chunk 882 tokens), and 2 / 5 / 5 embedding requests (12 in all). Voyage counted 44 tokens where the
service estimated 62 for four short texts (live test), so the estimate is the safe side, roughly 1.4 times the
vendor's count. The contents (and the index where there is one) are left out and are not counted.
