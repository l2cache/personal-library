# Personal Library service — documentation

Back-end of the personal library: Java 25, Spring Boot 4.2, PostgreSQL with pgvector. Project-wide commands are in the
repository `CLAUDE.md`.

| Topic | Read when |
|---|---|
| [build/build-and-run.md](build/build-and-run.md) | Building, testing or running the service; changing dependencies, profiles or the Docker image; adding an integration test |
| [architecture/modules.md](architecture/modules.md) | Adding code to a module, a new module or a cross-module call; reading the module dependency rules; touching `shared`, errors or ids |
| [architecture/aggregates.md](architecture/aggregates.md) | Adding or changing an aggregate root (ids, `@Version`, auditing, repositories) |
| [storage/pdf-large-objects.md](storage/pdf-large-objects.md) | Storing, reading or range-reading PDFs; changing `pdf_blob`; anything that touches PostgreSQL large objects |
| [storage/cache.md](storage/cache.md) | Needing a local file of a PDF (PDFBox); the cache directory, its budget and eviction; the rule that the cache is disposable |
| [catalog/file-streaming.md](catalog/file-streaming.md) | Changing how the reader gets the PDF (Range semantics) or `GET /api/books/{id}/pages` (printed page labels) |
| [catalog/book-aggregate.md](catalog/book-aggregate.md) | Changing the Book or Author aggregates, identification fields and their provenance, or `PATCH /api/books/{id}` |
| [catalog/catalog-search.md](catalog/catalog-search.md) | Changing `GET /api/books` (criteria, sorting, cursors), the `book_card` table and its search columns, browse by author; evaluating a criteria object from another module |
| [organization/tags-categories.md](organization/tags-categories.md) | Changing tags (owner and model, removal rules), the two-level category taxonomy, or their endpoints; assigning model tags |
| [organization/reading-state.md](organization/reading-state.md) | Changing favourites or reading status |
| [organization/collections.md](organization/collections.md) | Changing manual or smart collections, their endpoints or storage; resolving which books a collection holds from another module (`CollectionMembership`) |
| [catalog/catalog-ready-processing.md](catalog/catalog-ready-processing.md) | Changing what happens during upload after the PDF is stored: local extraction, cover, model identification and its fallback, crash recovery, the `BookCatalogued` event |
| [catalog/upload-eligibility.md](catalog/upload-eligibility.md) | Changing upload, eligibility limits or rejection codes; the books and file download endpoints (Range, ETag) |
| [processing/indexing-overview.md](processing/indexing-overview.md) | Getting the whole picture of indexing: every stage in order with its algorithm, the data flow from upload to discovery, measured sizes and a 40 GB extrapolation |
| [processing/pipeline-and-jobs.md](processing/pipeline-and-jobs.md) | Changing the job engine, leases, retries or the book's indexing status; adding a pipeline stage; the processing endpoints |
| [processing/text-extraction.md](processing/text-extraction.md) | Changing how page text is extracted or stored, the no-text-layer rule, character offsets, the cover backfill |
| [processing/highlight.md](processing/highlight.md) | Computing rectangles for a character range of the text (glyph positions, crop box, rotation, page breaks); `GET /api/books/{id}/highlight` |
| [processing/printed-pages.md](processing/printed-pages.md) | Changing how printed page labels are decided or inferred from headers and footers; `GET /api/books/{id}/pages` sources |
| [processing/toc-location.md](processing/toc-location.md) | Changing how the table-of-contents pages are located (user pages, outline, scoring) |
| [knowledge/summaries.md](knowledge/summaries.md) | Changing the SUMMARIZE stage: what is summarised, batch waves, reuse by input hash, `section_summary`, `SectionSummaries` |
| [knowledge/concept-graph.md](knowledge/concept-graph.md) | Changing the EXTRACT_KNOWLEDGE or LINK_KNOWLEDGE stages: parts, caps and gaps, concept canonicalisation, `concept*` tables, `/api/concepts`, `/api/books/{id}/knowledge` |
| [knowledge/references.md](knowledge/references.md) | Changing how referenced works are stored and resolved to books of the library, `work_reference*`, references and cited-by API |
| [knowledge/overlap.md](knowledge/overlap.md) | Changing the OVERLAP stage, `section_overlap`/`book_overlap`, or the readiness for discovery (`discoveryReadyAt`) |
| [discovery/starting-points.md](discovery/starting-points.md) | Changing discovery queries (`subject-books`, `prerequisites`, `next-reads`), `discovery_run`, the evidence score, the notes that explain an empty or partial result, run citations |
| [discovery/compare-approaches.md](discovery/compare-approaches.md) | Changing `conflicts` / `alternatives` (voices, candidate pairs, the stance decision, the approaches synthesis and its checks) |
| [discovery/overlap-and-related.md](discovery/overlap-and-related.md) | Changing `GET /api/discovery/overlap` or `GET /api/books/{id}/related` (sample passages, excerpt policy, reasons, readiness) |
| [discovery/graph-views.md](discovery/graph-views.md) | Changing or drawing the four graph reads (`/api/graph/books`, `/dependencies`, `/concept-graph`, `/neighbourhood`): edge kinds, the BUILDS_ON definition, cuts, timings |
| [discovery/connections.md](discovery/connections.md) | Changing `GET /api/concepts/{id}/chapters` (the sections of ready books that speak of a concept) |
| [processing/classify-stage.md](processing/classify-stage.md) | Changing the CLASSIFY stage: candidate tag generation, the tag, category and subcategory decisions and thresholds, category suggestions, the enrichment flag, re-classification |
| [processing/toc-and-sections.md](processing/toc-and-sections.md) | Changing how the contents are parsed, how entries are placed on pages, the section tree and its ranges, the two contents/kind decisions, the degraded-stage outcome, or reading the sections of a book (`SectionService`); `GET /api/books/{id}/sections` |
| [processing/chunking.md](processing/chunking.md) | Changing how the text is cut into chunks (sizes, kinds, overlap), the `chunk` tables, or how chunks are replaced when the text or the tree changes |
| [processing/embedding-spaces.md](processing/embedding-spaces.md) | Changing embeddings, the embedding space (vendor + model + dimensions), its HNSW index, the readiness of a book for questions, or the plan/obtain/store structure of `EMBED` |
| [retrieval/passage-search.md](retrieval/passage-search.md) | Searching passages: vector, full-text and hybrid search, scopes (books, collection predicate, section range), the result shape |
| [retrieval/scopes.md](retrieval/scopes.md) | Source scopes (five kinds), their JSON, question-time resolution, exclusion reasons, `POST /api/scopes/resolve` |
| [retrieval/passage-retrieval.md](retrieval/passage-retrieval.md) | The passage retriever: pipeline, `RetrievalSettings` defaults, reranker, relevance filter, citation data, `/api/search/passages` |
| [retrieval/retrieval-evaluation.md](retrieval/retrieval-evaluation.md) | Measuring retrieval variants (contextual embedding, reranker, doc2query) against the production search: the manual `retrievalEval` and `retrievalEvalTest` tasks, how to run on a database copy, outputs |
| [conversation/question-flow-overview.md](conversation/question-flow-overview.md) | Getting the whole picture of answering a question: every step from the composer to the cited page, which model each step calls, what is stored, measured cost and time |
| [conversation/model.md](conversation/model.md) | Conversations, the message tree, settings and the per-message snapshot, the conversation endpoints |
| [conversation/history.md](conversation/history.md) | Reopening a conversation, the active path, branches, regenerating an answer, the one-answer-at-a-time rule, the conversation list (search, order), titles |
| [conversation/answering-and-grounding.md](conversation/answering-and-grounding.md) | Asking a question: flow, grounding modes, relevance filter, strict-mode claim check and repair, SSE events, stub answers |
| [conversation/intents.md](conversation/intents.md) | Intents (answer, explain, summarize, translate and explain, apply, research), Auto routing, how an intent is stored per message, asking again with another intent, adding an intent |
| [conversation/comparison.md](conversation/comparison.md) | Comparing authors (intent COMPARE): per-author retrieval, the structured result and its rule checks, the disagreement check (stance decision), storage, stub keywords |
| [conversation/citations.md](conversation/citations.md) | Marker contract, citation fields and gaps, supporting span, excerpt policy, reader link, highlight rectangles and their backfill, relocation through the anchor, durability |
| [model/vendors-and-substitution.md](model/vendors-and-substitution.md) | Calling a model; choosing or adding a vendor; vendor and role resolution, substitution and auth errors; Voyage reranking; effort and temperature handling; the gateways |
| [model/classification.md](model/classification.md) | Making a typed classification decision (yes-no, choice, score); thresholds and `accepted`; request splitting, error codes, how a decision is logged |
| [model/decision-files.md](model/decision-files.md) | Writing or editing a decision file; `for-each` / `options-from`; adding a decision |
| [model/prompts.md](model/prompts.md) | Writing or editing a prompt file; hot reload, revisions, validation; adding a prompt validator |
| [model/llm-call-log.md](model/llm-call-log.md) | Reading or changing the `llm_call` table, the call-log endpoints or what a call row records |
| [model/batch.md](model/batch.md) | Vendor batch APIs (Anthropic, OpenAI, Voyage): submitting, polling, partial results, expiry, cancellation, recovery of a lost submit; making a stage batch-capable |
| [model/stub-vendor.md](model/stub-vendor.md) | Writing offline tests or e2e flows that need model answers; adding a `StubResponder` |
