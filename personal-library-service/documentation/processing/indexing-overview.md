# Indexing overview: algorithms, data flow and sizes

One page that follows a book from upload to "ready for discovery": the stages in order, the algorithm each one uses, what
it stores, and the sizes measured on a real library with an extrapolation to 40 GB. Each stage's topic file owns its
details and limits; this page links to them and does not replace them.

## Data flow

```
Upload (PDF ≤ 2,000 pages, ≤ 200 MiB)
 │  stored once as a PostgreSQL large object (pdf_blob, deduplicated by SHA-256)
 │  local extraction → cover PNG (600×1200) → the model identifies title/authors (1 call)
 ▼  BookCatalogued: one durable job per stage (processing_job)
 │
 ├─ COVER, EXTRACT_TEXT, PAGE_LABELS, TOC_LOCATE        local, no model (TOC_LOCATE: 1 decision only when unsure)
 ├─ TOC_PARSE      reads the contents pages with Anthropic (batch-capable)
 ├─ SECTION_MAP    builds the chapter/section tree (+ TypeSafe kind decisions)
 ├─ CHUNK          cuts the text into passages along the tree
 ├─ EMBED          one vector per passage, Voyage voyage-4 (batch-capable)
 │      ═══ the book is "Ready for questions" here ═══
 └─ enrichment (never holds up questions):
     CLASSIFY → model tags + category
     SUMMARIZE → section, chapter and book summaries
     EXTRACT_KNOWLEDGE → LINK_KNOWLEDGE → OVERLAP → "ready for discovery"
```

Every stage writes only while it holds its job's lease, and a stage's output becomes visible all at once. A crash or
restart resumes from the job table, and model answers are stored with a hash of their input, so a re-run does not pay
again. The engine takes the core stages of every book before any enrichment stage, so a large upload makes each book
ready for questions without waiting for the summaries of the books before it. The engine, leases, retries and batch
mode are in [pipeline-and-jobs.md](pipeline-and-jobs.md); upload and identification in
[../catalog/catalog-ready-processing.md](../catalog/catalog-ready-processing.md); PDF storage in
[../storage/pdf-large-objects.md](../storage/pdf-large-objects.md).

## Algorithms, stage by stage

| Stage | How it works | Details |
|---|---|---|
| EXTRACT_TEXT | Reads text page by page with PDFBox. Finds columns by cutting the page at empty vertical strips at least 8 pt wide, then reads regions left to right, top to bottom. Rejoins hyphenated words and normalises characters. Offsets count Unicode code points, so citations always point to exact text. A book has no text layer when fewer than 1 in 20 body pages carries 25 or more characters. | [text-extraction.md](text-extraction.md) |
| PAGE_LABELS | Uses the PDF's own page labels when it has them. Otherwise it collects number candidates from the top and bottom 8 % of each page, groups them by number style and by (printed number − PDF page), and accepts a run of 5 or more consistent pages. Gaps are bridged when nothing contradicts; nothing is guessed outside a run. | [printed-pages.md](printed-pages.md) |
| TOC_LOCATE | Order: the owner's page ranges, then a rich PDF outline, then a scorer, then nothing. The scorer looks at the first and last pages and scores each 0–1: a contents heading counts 0.45, lines ending in page numbers 0.45, dot leaders 0.10. It grows runs of up to 15 pages and prefers the detailed contents over the brief one. Only an ambiguous result asks one model decision. | [toc-location.md](toc-location.md) |
| TOC_PARSE | Sends the contents pages to the model in overlapping page windows with a fixed output schema, then merges the overlap away. A window that was cut off is split in two and asked again. | [toc-and-sections.md](toc-and-sections.md) |
| SECTION_MAP | Places each contents entry on its page through the printed-page offset, builds the section tree with character ranges, and gives each section a kind (chapter, front matter, bibliography and so on) by heuristic, with a TypeSafe decision when unsure. Falls back to the PDF outline or font-size headings. | [toc-and-sections.md](toc-and-sections.md) |
| CHUNK | Cuts each section's own text into passages that never cross a section boundary, closing at paragraph or sentence ends. Target 700 tokens, maximum 900, minimum 80; the next passage repeats 15 % of the previous one. Running headers and footers are left out of the text. Tokens are estimated without a model (about 4 Latin characters per token). | [chunking.md](chunking.md) |
| EMBED | One vector per passage from the active embedding space (Voyage voyage-4, 1024 dimensions). Each model's vectors are kept apart in their own space with their own partial HNSW cosine index (pgvector defaults m 16, ef_construction 64), half precision above 2,000 dimensions. Each passage also has a full-text column (`to_tsvector('simple', unaccented text)`, GIN index). | [embedding-spaces.md](embedding-spaces.md) |
| CLASSIFY | Builds a compact profile of the book (metadata, outline, opening passages, at most 24,000 tokens). Haiku proposes up to 8 tags; TypeSafe decisions then match them with existing tags (fuzzy name matching first) and pick a category and subcategory against thresholds. | [classify-stage.md](classify-stage.md) |
| SUMMARIZE | Haiku summarises every leaf section of 2,000 or more characters (up to 24,000 characters in, about 180 words out, citing up to 12 passages). A chapter summary is built from its section summaries; Sonnet writes the whole-book summary from the chapter summaries. | [../knowledge/summaries.md](../knowledge/summaries.md) |
| EXTRACT_KNOWLEDGE | Haiku reads the book in parts of about 14,000 characters, up to 500 parts (the whole text of a book up to the page limit), spread evenly over a longer book. Each part yields concepts with statements, relations and the works it cites. | [../knowledge/concept-graph.md](../knowledge/concept-graph.md) |
| LINK_KNOWLEDGE | Merges concepts across books: a name is compared only with candidates at cosine similarity 0.5 or more, and a merge is accepted at confidence 0.75 or more, in groups of 10. Cited works are matched to books of the library by title and author (up to 5 candidates), then by a decision. | [../knowledge/concept-graph.md](../knowledge/concept-graph.md), [../knowledge/references.md](../knowledge/references.md) |
| OVERLAP | Spreads up to 300 anchor passages over the book and compares them exactly with the other ready books. Pairs at cosine 0.75 or more become candidate section pairs, which a decision confirms in groups of 6. The book is then ready for discovery. | [../knowledge/overlap.md](../knowledge/overlap.md) |

**How a question uses the index.** Passage search runs two legs: the vector leg scans exactly for a scope of up to 3,000
chunks and uses the HNSW index otherwise; the full-text leg ranks with `ts_rank_cd`. Hybrid search gathers the best 40 passages of the vector leg and
the best 20 of the full-text leg and orders them by cosine similarity, and a relevance decision filters the result. The whole
question flow is in [../conversation/question-flow-overview.md](../conversation/question-flow-overview.md); see also
[../retrieval/passage-search.md](../retrieval/passage-search.md) and
[../retrieval/passage-retrieval.md](../retrieval/passage-retrieval.md).

## Sizes measured on a real library (2026-12-01)

Three processed books, voyage-4 active, one inactive openai `text-embedding-3-large` space.

| Book | Pages | Characters | Passages | Avg tokens | Tokens | Sections | PDF |
|---|---|---|---|---|---|---|---|
| Artificial Intelligence with Power BI | 348 | 481k | 280 | 510 | 143k | 187 | 20 MB |
| Programming DSLs in Kotlin | 74 | 125k | 73 | 578 | 42k | 37 | 1 MB |
| Test Automation Engineering Handbook | 276 | 396k | 272 | 423 | 115k | 213 | 17 MB |
| **Total** | **698** | **1.0M** | **625** | | **300k** | **437** | **38 MB** |

| Storage | Size |
|---|---|
| PDFs (large objects) | 39 MB |
| Passage vectors, two spaces (`chunk_embedding`) | 27 MB |
| HNSW index per space | 5 MB |
| Model-call log (`llm_call`) | 14 MB |
| Concept vectors (`concept_embedding`) | 11 MB |
| Passages with their full-text column (`chunk`) | 7.3 MB |
| Full-text index (`chunk_tsv_idx`) | 3.4 MB |
| Page text (`book_page`) | 4 MB |
| Concepts, mentions, summaries, sections | about 2 MB |
| **Whole database** | **123 MB** |

Rules of thumb from these books: about 0.9 passages and 430 tokens per page, and about 200 passages per book.

## Extrapolation to a 40 GB library

An estimate, not a measurement. PDF size per page varies widely (14 to 58 KB per page in the books above).

- **Books.** At about 20 MB per PDF, 40 GB is about 2,000 books and about 400,000 passages. `PassageSearchTimingIT`
  covers a similar size (450,000 chunks).
- **Database beyond the PDFs**, per embedding space: passage text and full-text index about 5 KB per passage (2 GB);
  a voyage-4 vector with its HNSW entry about 8.5 KB per passage (3.4 GB); pages, concepts, summaries and logs under
  1 GB. In total 5–7 GB. Each further space adds its vectors and index (about 6 GB for `text-embedding-3-large`); deleting
  an inactive space frees them ([embedding-spaces.md](embedding-spaces.md)).
- **Model work per average book** (about 230 pages): embedding about 100k tokens; summaries 20–60 Haiku calls; knowledge
  extraction 35–50 Haiku calls; classification about 5 calls; contents 1–3 calls; concept linking a handful of
  decisions. Batch indexing roughly halves the price of the contents and embedding calls in exchange for waiting up to a
  day ([pipeline-and-jobs.md](pipeline-and-jobs.md)).
