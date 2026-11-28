# Personal Library — Architecture

Status: design baseline for delivery (see [steps.md](steps.md)). This file is a **plan**, not a description of
implemented behaviour. Implemented facts go to the `documentation/` directories as each step ships (see
`.claude/rules/documentation.md`); they must never link here.

Source of truth for scope: `../../personal-library-requirements.md` (outside the repo). Requirement IDs (`R…`) used
here and in `steps.md` are defined in the traceability table at the end of `steps.md`.

---

## 1. Context and goals

A single-reader, local application. The reader uploads PDFs (library ≈ 40 GB), the application catalogues them,
indexes them with language models, and answers questions grounded in the books with citations that open the exact
passage in an integrated reader.

Quality attributes, in priority order:

1. **Evidence fidelity** — every book-based claim traces to a stored passage with printed page + PDF page, and the
   link keeps working after container recreation with an empty cache.
2. **Durability in PostgreSQL** — the database is the only durable store. Anything on local disk is a rebuildable
   cache.
3. **Operability for one person** — `docker compose up` and the library opens; no accounts; cost-aware model use
   (batch indexing, cheap models for extraction/classification).
4. **Changeability of model behaviour** — vendors, models and prompts change by editing files/config, never by
   recompiling; every model call is auditable.

Non-goals: multi-user, authentication, remote hosting, OCR of scanned PDFs (see open questions), EPUB or other formats.

---

## 2. Technology choices (verified 2026-11-28)

| Area | Choice | Version | Notes |
|---|---|---|---|
| Language/runtime | Java (Gradle toolchain) | 25 | Local JDK 25 already installed |
| Build | Gradle wrapper, Kotlin DSL, version catalog `gradle/libs.versions.toml` | 9.9.3 | Generate wrapper with the installed 9.9.2: `gradle wrapper --gradle-version 9.9.3` |
| Framework | Spring Boot | 4.2.0 | GA 2026-11-19 |
| AI abstraction | Spring AI BOM | 2.1.0 | GA 2026-11-19, baseline Boot 4.2. Ships `anthropic-java-core` 3.8.0 and `openai-java-core` 4.101.0 transitively |
| Modularity | Spring Modulith | 2.2.0 | `ApplicationModules.verify()` test enforces module boundaries |
| DB | PostgreSQL + pgvector, image `pgvector/pgvector:0.8.7-pg18` | PG 18, pgvector 0.8.7 | `pg19` tags exist but are new; stay on 18 |
| DB migrations | Flyway (Boot-managed) | 13.x | SQL migrations in `db/migration` |
| Persistence | Spring Data JDBC (aggregates) + `JdbcClient` (read models, vector/FTS queries) | Boot-managed | pgvector-java `com.pgvector:pgvector` 0.1.6 for the `vector` type |
| PDF | Apache PDFBox | 3.0.8 | Text + glyph positions, page labels, outline, page rendering |
| Prompt templating | JMustache (Boot-managed) + Jackson YAML for frontmatter | Boot-managed | `{{var}}` doesn't clash with Markdown |
| API docs | springdoc-openapi-starter-webmvc-ui | 3.2.1 | Feeds TypeScript type generation |
| Tests (service) | JUnit (Boot-managed, 6.x), AssertJ, Testcontainers | Testcontainers 2.0.5 | `@ServiceConnection` with the pgvector image |
| UI runtime | Node.js | 26.13.1 | Owner's install at `D:\development\tools\node\node-v26.13.1` (not first on PATH — see §11 "Node toolchain"). `engines.node: ">=26.13.1 <27"`, `.node-version`/`.nvmrc` = `26.13.1`, Docker build image `node:26.13.1-alpine`. All UI packages below declare engines compatible with Node 26 (checked 2026-11-28); note React Router 8.5 requires Node ≥ 22.22, so the PATH-default Node 22.16 would not work |
| UI language | TypeScript | 7.0.2 | Fallback 6.0.3 only if a tooling peer dependency (typescript-eslint) refuses 7.x — record the decision in UI docs |
| UI | React | 19.3.1 | |
| UI build | Vite + `@vitejs/plugin-react` | 8.4.0 / 6.3.0 | engines `^20.19 \|\| >=22.12` — Node 26 OK |
| Routing | React Router (declarative/data mode, not framework mode) | 8.5.3 | |
| Server state | TanStack Query | 5.108.4 | |
| Components | Mantine | 9.8.2 | Reduces bespoke CSS; dark mode for free |
| PDF reader | pdfjs-dist | 6.5.438 | Range requests, text layer, custom highlight overlay |
| API types | openapi-typescript | 7.13.0 | Generated `src/api/schema.ts`, committed |
| UI tests | Vitest, Testing Library React, MSW | 5.1.2 / 16.3.3 / 3.0.8 | |
| E2E | Playwright | 1.65.1 | Drives the compose stack |
| Lint | ESLint + typescript-eslint | 10.16.0 / 8.74.0 | |
| Containers | Docker 29, Compose v5 | — | Service: build `eclipse-temurin:25-jdk`, run `eclipse-temurin:25-jre`. UI: build `node:26.13.1-alpine`, run `nginx:1.30.8-alpine` (current stable line) |

Step 1 must confirm the Boot 4.2 / Spring AI 2.1 / Modulith 2.2 / springdoc 3.2 combination resolves and starts. If a
blocker appears, the fallback pair is **Spring Boot 4.1.3 + Spring AI 2.0.3** (Spring AI 2.0 targets Boot 4.0/4.1),
recorded in service documentation.

Model defaults (all configurable; see §8):

| Role | Requested vendor (requirements) | Default model | Runnable today with only Anthropic + OpenAI keys |
|---|---|---|---|
| generation (answers, summaries, knowledge extraction, TOC parsing, identification) | Anthropic | `claude-opus-5-5` for answers; `claude-haiku-5-5` for extraction-type prompts | yes |
| classification (tags, categories, concept canonicalisation, reference resolution) | "Jev" | configured Jev model | substituted by `openai` / `gpt-5.4-mini` while Jev has no credentials |
| embeddings | Voyage | `voyage-4` (1024 d) | yes: key `PL_VOYAGE_API_KEY` exists; the default embedding space is Voyage `voyage-4`. OpenAI `text-embedding-3-small` (1536 d) is the switchable alternative and the fallback only while `PL_VOYAGE_API_KEY` is absent |
| OpenAI alternatives | OpenAI | `gpt-5.5` (generation), `gpt-5.4-mini` (classification), `text-embedding-3-small` / `-large` | yes |

Important vendor facts that shape the design:

- Current Anthropic models (Opus 5.5, Sonnet 5.5, Haiku 5.5) **reject `temperature`/`top_p`/`top_k`**; they use
  adaptive thinking controlled by `effort` (`low`…`max`). Many current OpenAI reasoning models also ignore or reject
  temperature. Therefore temperature is a *capability-gated* setting (§8.6).
- Anthropic forbids forced `tool_choice` on current models — structured results use structured outputs
  (`output_config.format`), not forced tool calls.
- Spring AI 2.1 does **not** wrap the Anthropic Message Batches API or the OpenAI Batch API; the batch path calls the
  official SDK clients (`anthropic-java`, `openai-java`) that Spring AI already brings in.
- Spring AI has no Voyage module; Voyage is a small `RestClient`-based `EmbeddingModel` implementation.

---

## 3. Domain model

Bounded contexts are Spring Modulith application modules. Aggregates are the transactional consistency boundaries;
cross-aggregate references are by ID.

```
                ┌───────────── catalog ─────────────┐         ┌──── organization ────┐
 upload ──► Book ◄─── Author (many-to-many, ordered) │         │ Tag, Category tree,  │
   │        │  • PdfFile (→ storage.PdfBlob, LO oid)  │◄────────│ Collection (MANUAL / │
   │        │  • Cover image                          │  by id  │ SMART=saved criteria)│
   │        │  • identification fields + provenance   │         │ ReadingState         │
   │        │  • IndexingPlan (mode, TOC page hint)   │         └──────────────────────┘
   │        │  • Readiness (catalog / chat / discovery)
   │        └─────────────────────────────────────────┘
   ▼
 processing ── ProcessingRun (per book) ─► Stage jobs ─► BookText (pages, labels)
                                                       ─► SectionTree (TOC-derived)
                                                       ─► Chunks ─► Embeddings (per EmbeddingSpace)
 knowledge ── Concept graph (Concept, Mention, Relation), WorkReference(+Mentions),
              SectionSummary/BookSummary, Overlap (book & section pairs)
 retrieval ── Scope resolution, hybrid passage search (stateless service)
 conversation ── Conversation (tree of Messages) ─► Message ─► Passages used, Citations
 discovery ── DiscoveryRun (persisted results of discovery questions)
 model ── Vendor registry, PromptRepository, LlmGateway, LlmCall log, ModelBatch
 storage ── PdfBlob (large object), CacheDirectory
```

### 3.1 Key aggregates and entities

**Book** (catalog) — the thing on the shelf.
- Identity: UUIDv7 `BookId`.
- `PdfFile`: reference to a `PdfBlob` (storage), original filename, byte size, SHA-256, page count, PDF info dictionary.
- Identification: title, subtitle, authors (ordered `BookAuthor` → `Author`), edition, publisher, year, ISBN, language,
  description. Each field carries **provenance** (`USER`, `PDF_METADATA`, `MODEL`) — user-supplied fields are never
  overwritten by model discovery (R3.2).
- `Cover`: stored image (rendered from PDF page 1) + thumbnail.
- `IndexingPlan`: chosen mode `SYNC | BATCH`, optional user TOC page range(s), user tags captured at upload.
- `Readiness`: `catalogReadyAt`, `chatReadyAt`, `discoveryReadyAt` + current `IndexingStatus`
  (`PENDING, RUNNING, AWAITING_BATCH, READY, FAILED, NO_TEXT_LAYER`). These are what the UI badges show (R5.3).
- `ExcerptPolicy`: `FULL | SHORT | NONE` (default `SHORT`, ≤ 400 chars) — implements "excerpt where permitted" (R10.3).
- Reader state is in organization, not here.

**Author** (catalog) — normalised person name with sort key; browse-by-author (R6.3).

**ReadingState** (organization, keyed by BookId) — `favorite`, `readingStatus` (`UNREAD, WANT_TO_READ, READING,
FINISHED, ABANDONED`).

**Tag** (organization) — flat label; `BookTag(source = USER | MODEL, confidence)` so user tags live alongside model tags
(R3.3).

**Category** (organization) — subject taxonomy, two levels (category → subcategory) enforced by the aggregate;
`BookCategory(source = USER | MODEL)`. Model classification *suggests* assignments into existing categories and may
propose new ones flagged as suggestions (R6.6).

**Collection** (organization) — `MANUAL` (ordered set of BookIds; a book can be in many collections, R6.7) or `SMART`
(holds a `CatalogCriteria` value object; membership is evaluated at read time, so it always follows the matching books,
R6.8). `CatalogCriteria` is the same value object the catalog search API accepts — one concept, two uses.

**PdfBlob** (storage) — PostgreSQL large object OID + size + SHA-256. Deleting the row unlinks the LO (`lo` extension
`lo_manage` trigger).

**BookText** (processing) — `BookPage(pageNo, printedLabel, labelSource, text, charStart, charEnd)`. Character offsets
are global within the book's extracted text, so a passage is `(bookId, charStart, charEnd)` and can be mapped to pages.
`labelSource ∈ {PDF_PAGE_LABELS, HEADER_FOOTER, TOC_OFFSET, NONE}`.

**SectionTree** (processing) — `Section(parent, ordinal, level, kind CHAPTER|SECTION|PART|FRONT_MATTER|BACK_MATTER|APPENDIX,
title, printedPageLabel, pdfPageStart/End, charStart/End, source TOC|OUTLINE|HEADINGS|SYNTHETIC)`. This is "the chapters
the TOC lists" (R2.6) and the boundary set for chunking (R2.7).

**Chunk** (processing) — contiguous text inside exactly one leaf section: `ordinal, text, charStart/End,
pageStart/End, headingPath ("Part II › Ch 5 Bounded contexts › 5.2 …"), tokenCount`, generated `tsvector`. Never spans a
section boundary.

**EmbeddingSpace** (processing) — `(key, vendor, model, dimensions, status ACTIVE | BACKFILLING | RETIRED)`. Embeddings
are stored per `(chunk, space)`; switching vendors creates a new space and backfills ("OpenAI embeddings with additional
indexing", R12.2). Exactly one space is ACTIVE for retrieval.

**ProcessingRun / StageJob** (processing) — durable work items per book and stage (§5), the backbone of both sync and
batch indexing.

**Concept graph** (knowledge) — `Concept(name, normalizedName, description)`, `ConceptAlias`, `ConceptMention(concept,
chunk, kind DEFINES|EXPLAINS|APPLIES|CRITIQUES|MENTIONS, statement)` (the statement captures the author's position, used
for conflicts), `ConceptRelation(from, to, type PREREQUISITE_OF|ALTERNATIVE_TO|PART_OF|CONTRASTS_WITH, evidenceChunk,
confidence)`.

**WorkReference** (knowledge) — a work an author explicitly references: `citingBook, title, authors, year, rawText,
resolvedBookId?` plus `WorkReferenceMention(chunk, charStart/End, pdfPage)` so the reference points back to where the
author mentions it (R9.2).

**Summaries** (knowledge) — `SectionSummary(section, summary, keyPoints, supportingChunkIds)`, `BookSummary`.

**Overlap** (knowledge) — `BookOverlap(bookA, bookB, score, sharedRatioA, sharedRatioB)` and
`SectionOverlap(sectionA, sectionB, score, topicLabel, samplePairs)` (R9.4).

**Conversation** (conversation) — aggregate root holding title, default `ConversationSettings` and the active leaf.
- `ConversationSettings` = `SourceScope` × `GroundingMode` × `ModelSelection` × `RetrievalSettings`. Scope and grounding
  are **independent value objects** (R7.1).
- `SourceScope` (sealed): `SectionScope(bookId, sectionIds)`, `BookScope(bookId)`, `SelectedBooksScope(bookIds)`,
  `CollectionScope(collectionId)`, `LibraryScope`.
- `GroundingMode`: `STRICT_LIBRARY | LIBRARY_FIRST | GENERAL`.
- `ModelSelection`: vendor, model, effort (`LOW|MEDIUM|HIGH|XHIGH|MAX`), temperature (nullable, capability-gated).
- `RetrievalSettings`: `topK`, `perBookQuota`, `searchMode HYBRID|VECTOR|LEXICAL`, `neighborExpansion`, `rewriteQuery`.
- `Message` (entity, own table for size): `parentId` (tree), `role USER|ASSISTANT`, `intent`, content, `settingsSnapshot`
  (scope **resolved to concrete book/section IDs** at ask time), status, traceId. Branching = a new USER message whose
  parent is an earlier ASSISTANT message; regeneration = a new ASSISTANT sibling under the same USER message with
  different settings (R8.4).
- `MessagePassage` — the labelled passages (`P1…Pn`) given to the model.
- `Citation` — **denormalised snapshot** (title, authors, edition, chapter, section, printed page label, PDF page,
  excerpt, char range, `gaps[]`, `highlight` rectangles). Snapshot means citations survive re-indexing and cache loss
  (R10.2, R10.4, R11.6).

`Intent` (on USER messages): `ANSWER, EXPLAIN, SUMMARIZE, TRANSLATE_EXPLAIN, APPLY, RESEARCH, COMPARE` (R8.1–R8.3).

**DiscoveryRun** (discovery) — persisted input + result of a discovery query (subject → books, prerequisites, next
reads, alternatives, conflicts), with citations of the same shape as conversation citations.

**LlmCall / PromptRevision / ModelBatch** (model) — audit trail (§8.5).

### 3.2 Invariants worth encoding

- A Book is visible in the catalog only once `catalogReadyAt` is set; it is chat-eligible only with `chatReadyAt` in the
  ACTIVE embedding space; discovery features use only books with `discoveryReadyAt`.
- Retrieval never returns chunks outside the message's resolved scope (enforced in SQL, not in prompts).
- Citations reference passages that were actually supplied to the model for that message (unknown labels are dropped
  and logged).
- Upload eligibility: `application/pdf` with `%PDF-` magic, `size ≤ 209,715,200` bytes, `pageCount ≤ 2000`, opens
  without a user password. Both limits inclusive (R2.3).

---

## 4. Code structure

### 4.1 Repository layout

```
personal-library/
  CLAUDE.md                         common processes (build/test/run commands) — extended in step 1
  delivery/                         this plan (not documentation)
  personal-library-service/         Gradle (Kotlin DSL) project
    settings.gradle.kts, build.gradle.kts, gradle/libs.versions.toml, gradlew*
    Dockerfile
    src/main/java/com/personallibrary/...
    src/main/resources/application.yml, db/migration/, prompts/
    src/test/java/..., src/test/resources/
    documentation/
  personal-library-ui/              Vite + React + TS
    package.json, vite.config.ts, playwright.config.ts, Dockerfile, nginx.conf
    src/  e2e/
    documentation/
  personal-library-application/     wiring
    compose.yaml, compose.e2e.yaml, .env.example
    scripts/ (PowerShell: up.ps1, recreate.ps1, e2e.ps1, …)
    documentation/
../personal-library-data/           host data (outside repo): postgres/, e2e/, samples/
```

### 4.2 Service packages (Spring Modulith modules)

Base package `com.personallibrary`. Each module exposes a small API package (`<module>` root: services, events, value
types) and keeps `internal` subpackages private. REST controllers live in `<module>.web`.

| Module | Responsibility | Depends on |
|---|---|---|
| `shared` | IDs (UUIDv7), `TraceId`, error model (problem+json), time, pagination | — |
| `storage` | `PdfBlobStore` (LO write/stream/range), `CacheDirectory` (disposable local files, `PdfLocalCopy` materialisation) | shared |
| `model` | vendor registry, `LlmGateway`, `EmbeddingGateway`, `BatchGateway`, `PromptRepository`, `LlmCallLog`, model catalog/capabilities, stub vendor | shared |
| `catalog` | Book & Author aggregates, upload + eligibility, catalog-ready processing (cover, identification), catalog search, `BookCard` read model, file download | storage, model |
| `organization` | tags, categories, reading state, collections, smart collections | catalog (ids, criteria) |
| `processing` | stage pipeline/jobs, text extraction, page labels, TOC detection/parsing, section tree, chunking, embeddings & spaces, highlight geometry | storage, model, catalog (events) |
| `knowledge` | classification stage, summaries, concept graph, references, overlap | processing, model, organization |
| `retrieval` | scope resolution, hybrid search, neighbour expansion | processing, organization (collections) |
| `conversation` | conversations, answer orchestration (intents, grounding), citations | retrieval, model, knowledge (summaries) |
| `discovery` | discovery queries, related books | knowledge, retrieval, model |
| `system` | settings, info endpoint, LLM-call/prompt browsing API | model |

Communication from `catalog` to `processing` is via a Modulith application event (`BookCatalogued`) persisted with the
event publication registry, so a crash after upload still starts processing.

### 4.3 UI structure

```
src/
  app/           router, providers (QueryClient, Mantine), layout shell (sidebar: Library, Conversations,
                 Discovery, Collections; footer: Model calls, Settings)
  api/           schema.ts (generated), client.ts (typed fetch), sse.ts (POST + streamed events)
  features/
    library/     cover grid, search bar + filters (CatalogCriteria editor), author browser
    upload/      upload dialog + progress
    book/        book page: metadata edit, readiness, TOC, tags/categories/collections, related, overlap, references
    reader/      pdf.js viewer, TOC sidebar, page label display, highlight overlay
    organization/ tags, category tree editor, collections, smart collections
    conversations/ list, conversation view (message tree, branch switcher), composer (scope, grounding, model,
                 effort, temperature, retrieval, intent), citations & per-author evidence panels
    discovery/   starting point, connections, compare approaches, overlap
    system/      LLM-call log list/detail, prompt registry, model availability, settings, embedding spaces
  shared/        components (BookCover, ReadinessBadge, CitationChip, PageRef "p. 23 · PDF 41"), hooks, utils
e2e/             Playwright specs (requirements end-to-end check)
```

Routes (stable, shareable):

| Route | Screen |
|---|---|
| `/` | Library (cover grid, search, filters) — the app opens here, no sign-in (R0.2) |
| `/books/:bookId` | Book page |
| `/books/:bookId/read?page=41&citation=:citationId` | Reader at PDF page 41 with the citation highlighted |
| `/books/:bookId/read?page=41&hl=:charStart-:charEnd` | Reader with an ad-hoc passage highlight (search results) |
| `/authors`, `/authors/:authorId` | Author browser |
| `/collections/:collectionId` | Manual or smart collection |
| `/categories/:categoryId` | Category/subcategory browse |
| `/conversations`, `/conversations/:id?message=:messageId` | Conversations |
| `/discovery` | Discovery tabs |
| `/system/llm-calls`, `/system/llm-calls/:id` | Model call log |
| `/settings` | Settings, prompts, models, embedding spaces |

---

## 5. Processing pipeline

### 5.1 Phases

```
POST /api/books (multipart)         ── synchronous request ──────────────────────────────┐
  1. stream file → LO (digest, byte count, magic check)                                   │
  2. local copy (cache) → PDFBox open with temp-file cache → page count, encryption check │ eligibility
  3. reject (rollback ⇒ LO removed) or continue                                           │
  4. LOCAL (no LLM): PDF info dict, page labels, outline, text of first/last pages,       │
     render page 1 → cover + thumbnail                                                    │ catalog-ready
  5. MODEL (minimal, online): identify-book prompt for fields the user did not supply     │
     (skipped entirely if title+author given) → Book.catalogReadyAt                       │
  6. publish BookCatalogued(bookId, indexingMode)  → 201 Created with BookDetail ─────────┘
                                                                                          
Background ProcessingRun (stages are durable jobs; SYNC = online calls now, BATCH = vendor batch APIs)
  EXTRACT_TEXT      local   per-page text with deterministic PDFBox settings; NO_TEXT_LAYER detection
  PAGE_LABELS       local   printed labels: PDF /PageLabels → header/footer number detection → none
  TOC_LOCATE        local   user page range wins; else outline; else detect TOC pages in first 40 / last 40 pages
  TOC_PARSE         model*  parse TOC page text → entries (title, level, printed page)   [skipped if outline used]
  SECTION_MAP       local   printed page → PDF page via labels (or offset fit); refine by heading search;
                            build SectionTree; fallback: font-size heading detection, then synthetic sections
  CHUNK             local   section-bounded chunks (~700 tokens, 15 % overlap within a section)
  EMBED             model*  embeddings in ACTIVE space  ──────────────────────────► chatReadyAt
  CLASSIFY          model*  tags, categories (classification role)
  SUMMARIZE         model*  section summaries (leaf → chapter → book)
  EXTRACT_KNOWLEDGE model*  concepts, mentions+statements, relations, work references per section
  LINK_KNOWLEDGE    model*  canonicalise concepts across library, resolve references to owned books
  OVERLAP           local   chunk-ANN against other books → book & section overlap ──► discoveryReadyAt
* model stages go through BatchGateway in BATCH mode, LlmGateway in SYNC mode.
```

Interpretation (to confirm, §13): "synchronous" catalog processing = the upload request returns only after the book is
catalog-ready. "Synchronous" indexing = immediately executed with online API calls by background workers (the request
does not block for minutes); "batch" = submitted to vendor batch APIs (lower cost, completion up to 24 h).

### 5.2 Job engine

- Table `processing_job` with `FOR UPDATE SKIP LOCKED` polling by a small worker pool (`@Scheduled` + virtual threads).
  Stage DAG is code (`StageDefinition` list); each stage implements `Stage { prepare(), runOnline(), toBatchRequests(),
  applyBatchResults() }` so one stage definition serves both modes.
- Retries with exponential backoff; idempotent stage outputs (delete-and-rewrite per book/stage within a transaction).
- BATCH: `prepare` + `toBatchRequests` → `BatchGateway.submit` (one `model_batch` per vendor per stage per book, or
  grouped across books) → job state `AWAITING_BATCH` → poller (`BatchPoller`, every 60 s, configurable) fetches results
  → `applyBatchResults` → next stage. Embedding vendors without a batch API run EMBED online in the background even in
  BATCH mode (documented in the stage).
- Restart-safe: everything is in tables; on startup stale `RUNNING` jobs past their lease return to `PENDING`.
- Switching mode for a pending book (`POST /api/books/{id}/indexing {mode}`) is allowed for stages not yet submitted.

### 5.3 Large PDFs without heap pressure

- Upload: Spring multipart spools to disk (`file-size-threshold` small). The service copies the part stream into the LO
  via `LargeObject.getOutputStream()` wrapped in `DigestInputStream` and a counting stream that aborts beyond the limit.
  Requires a transaction (LO API needs non-autocommit) — the whole upload is one transaction.
- PDFBox always opens from a local file (`RandomAccessReadBufferedFile`) with temp-file-only stream cache. The local file
  is a `PdfLocalCopy` in the cache directory, materialised from the LO on demand and evictable (LRU by size budget).
- Download and reader: `GET /api/books/{id}/file` serves directly from the LO with `seek` for HTTP `Range` (pdf.js
  requests ranges), with `Accept-Ranges`, `Content-Length`, `ETag = sha256`. No cache needed — URLs work with an empty
  cache by construction (R11.6).
- An integration test runs the upload of an exactly-200-MiB PDF in a test JVM with a small max heap (§11).

### 5.4 TOC, printed pages and sections

- **Printed page vs PDF page**: PDF page = 1-based physical index ("book page" in the requirements). Printed label from
  `/PageLabels` if present; otherwise header/footer detection: take the numeric token in the top/bottom 8 % of each page,
  fit runs of consecutive pages with constant offset, accept runs ≥ 5 pages; roman numerals supported. Gaps stay `null`
  and become citation gaps.
- **TOC at front or back**: candidates scored in the first 40 and last 40 pages (keyword "Contents"/localised
  equivalents, density of lines ending in numbers, dot leaders). User-supplied PDF page range overrides detection and
  the model is not asked to find it (R3.2).
- **Mapping TOC printed pages → PDF pages**: via label map; if labels are missing, fit a single offset using headings
  found in page text (fuzzy title match near the top of candidate pages).
- **Fallbacks**: PDF outline (no model) when it has ≥ 3 top-level entries and no TOC pages were given; heading detection
  from font sizes; finally synthetic fixed-size sections ("Pages 1–20") so chunking always has boundaries.

### 5.5 Highlight geometry

- Extraction is deterministic for a given `extractor_version` (PDFBox version + settings). A passage is a char range.
- `HighlightService.rectangles(bookId, charStart, charEnd)` re-extracts the affected page(s) with glyph positions from the
  local copy and returns rectangles normalised to the page crop box (0…1, rotation-corrected), merged per line.
- Citations compute and **persist** their rectangles when the answer completes, so following a citation after
  recreation needs only the DB + LO. Ad-hoc highlights (search results) are computed on demand.
- If `extractor_version` changes, the book is re-extracted (new chunks); existing citations keep their snapshots.

---

## 6. Retrieval

- **Scope resolution** (`ScopeResolver`): `SourceScope` → concrete `(bookIds, sectionIds?)` restricted to chat-ready
  books; collection scopes are resolved at ask time (smart collections evaluated then) and snapshotted on the message.
- **Hybrid search** (`PassageSearch`):
  - vector: `chunk_embedding` in the ACTIVE space, cosine, top N per scope; pgvector HNSW with
    `hnsw.iterative_scan = relaxed_order` for filtered queries; for small scopes (one book/section) the planner's exact
    scan is fine.
  - lexical: `chunk.tsv` (`simple` config + `unaccent`, language-agnostic) with `websearch_to_tsquery`.
  - fusion: reciprocal rank fusion; then per-book quota (diversity for comparisons) and optional neighbour expansion
    (adjacent chunk in the same section).
  - query rewriting for follow-ups (condense history into a standalone query) — a cheap model call, logged.
- **Vector storage across spaces**: `chunk_embedding.embedding` is an unconstrained `vector`; each space gets a partial
  expression index `USING hnsw ((embedding::vector(N)) vector_cosine_ops) WHERE space_id = :id` (`halfvec(N)` for
  N > 2000, e.g. `text-embedding-3-large`). Queries use the same expression. Indexes are created by
  `EmbeddingSpaceRegistry` when a space is registered (not by Flyway, since spaces are configuration).
- Search results always carry `headingPath`, page range and printed labels, so "passages found in search retain their
  place in the book" (R2.7).

---

## 7. Answers and citations

### 7.1 Orchestration

`AnswerService` handles a USER message:

1. Build history = path root → parent (branch-aware).
2. Resolve scope; rewrite query if follow-up; retrieve passages (intent-specific: SUMMARIZE uses section summaries +
   their supporting chunks; COMPARE retrieves per book with quotas; RESEARCH runs a tool loop).
3. Choose prompt `answer/<intent>.md` and grounding block `answer/grounding-<mode>.md`; render with passages labelled
   `[P1]…[Pn]` (each passage header gives book, author, chapter/section path, printed page, PDF page).
4. Stream via `LlmGateway.stream` → SSE to UI: events `passages`, `delta`, `citation`, `done`, `error`.
5. On completion: parse markers, create `Citation`s, compute highlights, persist, log.

### 7.2 Output contract (vendor-neutral)

- The model writes Markdown with inline markers `[P3]` (one or more per claim). In `LIBRARY_FIRST` and `GENERAL`
  modes, sentences from general knowledge are wrapped `<gk>…</gk>`; the UI renders them with a "General knowledge" label
  (R7.9, R7.10).
- `STRICT_LIBRARY`: the grounding prompt requires every substantive sentence to cite; if the scope does not answer, the
  model states what the sources establish and where their evidence ends (R7.8). A post-check flags uncited substantive
  sentences; if any exist, a single repair pass is requested (logged as a separate call with `parent_call_id`).
- Vendor-native citation features (Anthropic citations) are deliberately not used: they are incompatible with
  structured outputs and not portable to OpenAI; the marker contract works for every vendor and for the stub.
- COMPARE uses structured output (JSON schema): per author/book → definitions, assumptions, limitations, positions,
  each item with passage labels; plus `disagreements[]` with sides. Rendered as per-author columns and a disagreement
  table; each author's evidence panel lists only that author's citations (R8.3, R10.7).
- RESEARCH uses tool calling (`search_passages`, `get_outline`, `read_passage`) within the resolved scope, at most 8
  rounds; every passage the tools return gets a label and may be cited (R8.2).

### 7.3 Citation construction

For each marker: passage → chunk → narrow to the best-matching sentence span inside the chunk (lexical overlap with the
claim sentence; fallback whole chunk) → page(s) → snapshot fields:

| Field | Source | Gap if missing |
|---|---|---|
| title, author(s), edition | Book | `EDITION_UNKNOWN` etc. |
| chapter, section | SectionTree ancestors of the chunk's section | `NO_CHAPTER` (synthetic sections) |
| printed page | BookPage.printedLabel | `NO_PRINTED_PAGE` |
| book (PDF) page | BookPage.pageNo | never missing |
| excerpt | span text, truncated per ExcerptPolicy | `EXCERPT_NOT_PERMITTED` |

UI shows "p. 23 · PDF p. 41"; the link is `/books/:id/read?page=41&citation=:cid` (R10.6).

---

## 8. Model layer and prompt management

### 8.1 Vendors

`Vendor` = `(key, kind, credentials, baseUrl, available)`. Built-ins:

| Key | Chat | Embeddings | Batch | Implementation |
|---|---|---|---|---|
| `anthropic` | yes | — | Message Batches | Spring AI `AnthropicChatModel` built programmatically; batch via `anthropic-java` client |
| `openai` | yes | yes | Batch API (chat + embeddings) | Spring AI `OpenAiChatModel` / `OpenAiEmbeddingModel`; batch via `openai-java` |
| `voyage` | — | yes | none assumed (EMBED runs online) | custom `EmbeddingModel` over `RestClient` (`POST /v1/embeddings`) |
| `jev` | yes | — | none assumed | **assumed OpenAI-compatible Chat Completions** at `PL_JEV_BASE_URL` with bearer `PL_JEV_API_KEY`; reuses `OpenAiChatModel` with a custom base URL. If the real API differs, only this adapter changes |
| `stub` | yes | yes | yes (simulated latency) | deterministic, offline; used by all automated tests and the automated e2e |

Model clients are built by the `VendorRegistry` only when credentials are present; Spring AI model auto-configuration
is disabled (`spring.ai.model.*=none`) so missing keys never break startup. `/api/models` reports availability.

### 8.2 Prompts as files

- Location: `src/main/resources/prompts/**.md` (the "application resources directory"). At runtime the service reads
  from `PL_PROMPTS_DIR` (compose bind-mounts the repo's `src/main/resources/prompts` there); the classpath copy is the
  fallback. Each use checks the file's mtime/hash (cheap), so edits take effect on the next call without restart or
  recompilation (R12.5).
- Format:

```markdown
---
id: answer/compare            # defaults to path
version: 3                    # human-managed; logged
role: generation              # generation | classification
vendor: anthropic             # requested vendor (R12.4)
model: claude-opus-5-5        # requested model
effort: high                  # optional default
max-tokens: 16000
output-schema: schemas/compare.json   # optional, structured output
variables: [question, passages, grounding, userLanguage]
---
System and user sections in Markdown, using {{variables}} …
```

- Validation at load: required keys, declared variables match template usage, schema file exists. An invalid edit
  keeps the last valid revision active and surfaces an error in `/api/prompts` and the logs.
- Every distinct content hash is stored in `prompt_revision` (prompt id, version, sha256, frontmatter, body). Calls
  reference the revision, so a result can be traced even if someone edited a file without bumping `version` (R12.7).

### 8.3 Effective vendor/model resolution

1. Per-request override (conversation `ModelSelection` for answer prompts only).
2. Prompt frontmatter `vendor`/`model`.
3. If that vendor is unavailable: `personal-library.models.substitutions.<vendor>` (e.g. `jev → openai/gpt-5.4-mini`).
   Substitution is logged on every call (`vendor_requested` vs `vendor`), shown in the UI, and can be disabled
   (`strict-vendors: true` makes the call fail instead).

Embeddings have no prompts: `personal-library.embeddings.spaces` defines spaces; `active-space` selects one; the
requested default (`voyage/voyage-4`) is used when available, otherwise the configured fallback space
(`openai/text-embedding-3-small`).

### 8.4 Gateway API (module `model`)

```
LlmGateway.complete(PromptCall) -> LlmResult            // text or structured
LlmGateway.stream(PromptCall, sink) -> LlmResult
LlmGateway.withTools(PromptCall, tools, maxRounds) -> LlmResult
BatchGateway.submit(List<PromptCall>) -> BatchHandle ; poll(handle) ; results(handle)
EmbeddingGateway.embed(space, texts, purpose) -> vectors ; submitBatch(...) where supported
PromptCall = prompt id + variables + overrides + context (traceId, purpose, bookId?, messageId?)
```

All calls (online, streamed, batched, embeddings) are logged by the gateway itself, not by callers.

### 8.5 LLM call log

Table `llm_call`: id, trace_id, parent_call_id, purpose, role, prompt_revision_id, prompt_id, prompt_version,
vendor_requested, model_requested, vendor, model, mode (`ONLINE|STREAM|BATCH|EMBEDDING`), parameters (jsonb, incl.
ignored/unsupported ones), request (jsonb, vendor-neutral messages), response (jsonb), response_text, status, error,
input/output/cache-read/cache-write/reasoning tokens, latency_ms, model_batch_id, batch_custom_id, book_id,
conversation_id, message_id, started_at, finished_at (R12.6). Embedding calls store input count and token usage, not the
vectors. `trace_id` ties together all calls of one upload/indexing run/question. UI: filterable list and a detail view
with prompt revision diff against the current file (R12.7).

### 8.6 Effort and temperature

`ModelCatalog` (config) lists selectable models with capabilities: `supportsEffort`, effort levels, `supportsTemperature`,
context window, `structuredOutput`, `tools`. Effort maps to Anthropic `output_config.effort` and OpenAI
`reasoning_effort`. Temperature is sent only when supported; the UI disables the slider with an explanation otherwise,
and the log records the selected-but-unsupported value under `parameters.ignored` (R7.11).

### 8.7 Stub vendor

Deterministic, so tests assert real behaviour:
- Embeddings: hashed bag-of-words (+ bigrams) into a fixed-dimension unit vector — similar texts are close.
- Chat: a `StubResponder` per prompt id produces plausible outputs from the rendered variables (e.g. TOC parsing with a
  regex over the TOC text; identification from the first page's largest line; answers that cite the top passages with
  `[P1]` / `[P2]`; compare JSON citing each book's passages).
- Batch: completes after `personal-library.models.stub.batch-latency` (default 0 in tests, 20 s in the e2e so "pending"
  is observable).

---

## 9. API surface (outline)

All JSON under `/api`, errors as `application/problem+json` with machine codes (e.g. `UPLOAD_TOO_LARGE`,
`UPLOAD_TOO_MANY_PAGES`, `UPLOAD_NOT_PDF`, `UPLOAD_ENCRYPTED`, `UPLOAD_DUPLICATE`). OpenAPI at `/v3/api-docs`.

| Area | Endpoints |
|---|---|
| System | `GET /api/system/info`, actuator `health` |
| Books | `POST /api/books` (multipart `file` + `metadata` JSON: title, authors, tocPages, tags, indexingMode) · `GET /api/books?…CatalogCriteria` · `GET/PATCH /api/books/{id}` · `GET /api/books/{id}/cover?size=thumb|full` · `GET /api/books/{id}/file[?download=true]` (Range) · `GET /api/books/{id}/pages` (label map) · `GET /api/books/{id}/sections` · `GET /api/books/{id}/processing` · `POST /api/books/{id}/indexing` · `GET /api/books/{id}/highlight?start&end` · `GET /api/books/{id}/related` · `GET /api/books/{id}/references` · `GET /api/books/{id}/overlaps` |
| Authors | `GET /api/authors`, `GET /api/authors/{id}` |
| Organization | `PUT /api/books/{id}/reading-state` · tags CRUD + `PUT /api/books/{id}/tags` · categories tree CRUD + `PUT /api/books/{id}/categories` · collections CRUD (`kind`, `criteria`) · `PUT/DELETE /api/collections/{id}/books/{bookId}` · `GET /api/collections/{id}/books` |
| Search | `POST /api/search/passages {query, scope, retrieval}` |
| Conversations | `POST/GET /api/conversations` · `GET/PATCH /api/conversations/{id}` (tree, settings) · `POST /api/conversations/{id}/messages {parentId, text, intent, settings}` → SSE · `POST /api/messages/{id}/regenerate {settings}` → SSE · `PUT /api/conversations/{id}/active-leaf` · `GET /api/citations/{id}` |
| Discovery | `POST /api/discovery/subject-books` · `POST /api/discovery/prerequisites` · `POST /api/discovery/next-reads` · `GET /api/concepts/{id}` (+chapters) · `POST /api/discovery/alternatives` · `POST /api/discovery/conflicts` · `GET /api/discovery/overlap?bookA&bookB` · `GET /api/discovery/runs/{id}` |
| Models | `GET /api/models` · `GET /api/prompts` · `GET /api/prompts/{id}/revisions` · `GET /api/llm-calls?…` · `GET /api/llm-calls/{id}` · `GET/POST /api/embedding-spaces[/{key}/activate]` · `GET/PUT /api/settings` |

---

## 10. Database schema outline

Extensions: `vector`, `lo`, `pg_trgm`, `unaccent`. All IDs `uuid` (UUIDv7). Timestamps `timestamptz`.

```
storage       pdf_blob(id, oid oid, size_bytes, sha256 unique, created_at)  + lo_manage trigger
catalog       book(id, pdf_blob_id, original_filename, page_count, pdf_info jsonb, title, subtitle, edition,
                   publisher, published_year, isbn, language, description, field_provenance jsonb,
                   indexing_mode, toc_page_ranges int4multirange, indexing_status, catalog_ready_at,
                   chat_ready_at, discovery_ready_at, excerpt_policy, extractor_version, created_at, updated_at)
              author(id, display_name, sort_name, normalized_name unique)
              book_author(book_id, author_id, ordinal, role)
              book_image(id, book_id, kind COVER|THUMB, media_type, width, height, bytes bytea)
              book_card(book_id pk, denormalised: title, authors text, tags text[], categories uuid[], status,
                        favorite, readiness, search_tsv tsvector, trgm title index)   -- catalog read model
organization  reading_state(book_id pk, favorite, reading_status, updated_at)
              tag(id, name, normalized_name unique); book_tag(book_id, tag_id, source, confidence)
              category(id, parent_id null, name, ordinal; unique(parent_id, name); depth ≤ 2 by trigger/check)
              book_category(book_id, category_id, source, confidence)
              collection(id, name unique, kind, description, criteria jsonb null, created_at)
              collection_book(collection_id, book_id, position, added_at)
              user_settings(id = 1, language, default_model_selection jsonb, default_retrieval jsonb)
processing    processing_job(id, book_id, stage, mode, status, attempts, run_after, lease_owner, lease_until,
                             model_batch_id, error, trace_id, created_at, updated_at)
              book_page(book_id, page_no, printed_label, label_source, text, char_start, char_end, pk(book_id,page_no))
              section(id, book_id, parent_id, ordinal, level, kind, title, printed_page_label, pdf_page_start,
                      pdf_page_end, char_start, char_end, source)
              chunk(id, book_id, section_id, ordinal, text, char_start, char_end, page_start, page_end,
                    heading_path, token_count, tsv tsvector generated)  -- GIN(tsv), btree(book_id, section_id)
              embedding_space(id, key unique, vendor, model, dimensions, status, created_at)
              chunk_embedding(chunk_id, space_id, embedding vector, pk(chunk_id, space_id))  + partial HNSW per space
              book_embedding_state(book_id, space_id, status, completed_at)
knowledge     concept(id, name, normalized_name unique, description); concept_alias(concept_id, alias)
              concept_embedding(concept_id, space_id, embedding vector)
              concept_mention(id, concept_id, chunk_id, book_id, kind, statement)
              concept_relation(id, from_concept_id, to_concept_id, type, evidence_chunk_id, book_id, confidence)
              work_reference(id, citing_book_id, title, authors, year, raw_text, resolved_book_id, confidence)
              work_reference_mention(id, work_reference_id, chunk_id, char_start, char_end, pdf_page)
              section_summary(section_id pk, summary, key_points jsonb, supporting_chunk_ids uuid[], llm_call_id)
              book_summary(book_id pk, summary, key_points jsonb, llm_call_id)
              book_overlap(book_a, book_b, space_id, score, shared_ratio_a, shared_ratio_b, computed_at)
              section_overlap(section_a, section_b, score, topic_label, sample_pairs jsonb)
conversation  conversation(id, title, settings jsonb, active_leaf_message_id, created_at, updated_at)
              message(id, conversation_id, parent_id, role, intent, content, structured jsonb, settings_snapshot jsonb,
                      status, trace_id, created_at)
              message_passage(message_id, label, chunk_id, rank, score)
              citation(id, message_id null, discovery_run_id null, ordinal, label, chunk_id null (set null on delete),
                       book_id, section_id null, title, authors, edition, chapter_title, section_title,
                       printed_page_label, pdf_page, pdf_page_end, char_start, char_end, excerpt, gaps text[],
                       highlight jsonb)
discovery     discovery_run(id, kind, input jsonb, result jsonb, trace_id, created_at)
model         prompt_revision(id, prompt_id, version, sha256, frontmatter jsonb, body, first_seen_at; unique(prompt_id, sha256))
              llm_call(... §8.5 ...)  -- btree(trace_id), (book_id), (message_id), (started_at desc)
              model_batch(id, vendor, vendor_batch_id, status, request_count, submitted_at, completed_at, error)
modulith      event_publication (Spring Modulith JDBC registry)
```

---

## 11. Compose topology and runtime

```
host:  ../personal-library-data/postgres  ──bind──►  postgres:/var/lib/postgresql   (pg18 image layout)
       personal-library-service/src/main/resources/prompts ──bind (ro)──► service:/app/prompts

 browser ─► ui (nginx, :8080 published on 127.0.0.1) ── /api, /v3 ──► service (:8081, internal)
                                                                         │
                                                                         ├─► postgres (:5432 internal; 127.0.0.1:55432 for dev)
                                                                         └─► volume pl-cache:/var/cache/personal-library (disposable)
```

- Services: `postgres` (`pgvector/pgvector:0.8.7-pg18`, healthcheck `pg_isready`), `service` (multi-stage
  Dockerfile, depends_on healthy postgres, healthcheck actuator), `ui` (multi-stage build → nginx; SPA fallback; proxy
  with `proxy_buffering off` for SSE and `client_max_body_size 210m`).
- Env (`.env.example`): `PL_ANTHROPIC_API_KEY`, `PL_OPENAI_API_KEY`, `PL_VOYAGE_API_KEY`, `PL_JEV_BASE_URL`, `PL_JEV_API_KEY`,
  `PL_MODEL_PROFILE` (`default` | `stub`), `PL_DATA_DIR`, `PL_HTTP_PORT`, `POSTGRES_PASSWORD`.
- Cache volume is named and disposable: `scripts/recreate.ps1 -WipeCache` removes containers and the cache volume and
  starts again — the recreation check for R11.4–R11.6.
- `compose.e2e.yaml` overrides project name (`pl-e2e`), data dir (`../personal-library-data/e2e`), port, and stub
  profile, so e2e never touches the real library.
- Postgres settings tuned for large objects and vectors: `shared_buffers`, `maintenance_work_mem` (HNSW builds),
  `max_wal_size`. Backup of the data directory is the owner's responsibility (documented).

Local development: `docker compose up postgres` + `./gradlew bootRun` (profile `local`) + `npm run dev` (Vite proxy
`/api` → `localhost:8081`).

**Node toolchain.** The UI targets Node 26.13.1. On the owner's machine it is installed at
`D:\development\tools\node\node-v26.13.1` but the PATH default is Node 22, so every shell session that runs `npm`/`npx`
must first prepend it:

```powershell
$env:Path = "D:\development\tools\node\node-v26.13.1;$env:Path"; node -v   # must print v26.13.1
```

`package.json` sets `engines.node` to `>=26.13.1 <27` and `.npmrc` sets `engine-strict=true`, so running with Node 22
fails fast instead of producing confusing errors. Scripts in `personal-library-application/scripts/` that invoke npm
(e.g. `e2e.ps1`) accept `-NodeHome` (default `D:\development\tools\node\node-v26.13.1`, overridable via
`PL_NODE_HOME`) and prepend it themselves. No Gradle node plugin is used (the UI is built by npm and by its Docker
image); if one is ever introduced it must pin Node 26.13.1 or point at `PL_NODE_HOME`.

---

## 12. Testing strategy

| Level | Tooling | What | Runs in |
|---|---|---|---|
| Unit | JUnit, AssertJ | pure domain logic: eligibility, page-label fitting, TOC scoring, section mapping, chunker, RRF fusion, citation marker parsing, scope resolution rules, prompt frontmatter parsing, criteria → SQL | `./gradlew test` |
| Module | Spring Modulith `ApplicationModules.verify()` | module boundaries | `./gradlew test` |
| Integration | `@SpringBootTest` + Testcontainers pgvector (singleton container, `@ServiceConnection`), stub vendor | repositories, LO streaming, pipeline end-to-end per stage, batch path with stub batches, retrieval SQL, SSE answers, citations, LLM log rows | `./gradlew test` |
| Large-file | dedicated Gradle `Test` task `largeFileTest` with `maxHeapSize = 256m` | exactly 209,715,200-byte PDF accepted, +1 byte rejected, 2000 pages accepted, 2001 rejected; download Range | `./gradlew check` |
| Prompt contract | JUnit | every prompt file parses; variables match; schemas valid; every prompt has a stub responder | `./gradlew test` |
| Live (opt-in) | JUnit tag `live`, `./gradlew liveTest` | one smoke per vendor role when keys exist; never in default build | manual |
| UI unit/component | Vitest + Testing Library + MSW | components, hooks, SSE parser, citation rendering, criteria editor | `npm test` |
| UI type/lint | `tsc --noEmit`, ESLint, `npm run api:check` (generated schema up to date) | | `npm run check` |
| E2E | Playwright against `compose.e2e.yaml` (stub profile) | requirement scenarios; final step runs the requirements' end-to-end check including container recreation | `scripts/e2e.ps1` |

Fixtures: `TestPdfFactory` (test sources) generates PDFs programmatically — TOC at front or back, roman + arabic
`/PageLabels`, footer-printed numbers without labels, PDF outline on/off, bibliography, an encrypted PDF, exact-size
padding, N-page books. Sample books for manual/e2e runs are generated by `./gradlew generateSamplePdfs` from text
fixtures (two synthetic authors disagreeing about service boundaries), written to `../personal-library-data/samples`.
No copyrighted PDFs in the repo.

---

## 13. Key decisions and trade-offs

| # | Decision | Alternatives | Why / trade-off |
|---|---|---|---|
| D1 | Modular monolith (Spring Modulith) | microservices; flat layered app | One user, one process; modules keep the domain contexts honest. Cost: discipline around module APIs, verified by test |
| D2 | Spring Data JDBC aggregates + `JdbcClient` | JPA/Hibernate; jOOQ | Aggregates map cleanly, no lazy-loading surprises; vector/FTS SQL is hand-written anyway. Cost: more manual mapping for jsonb/vector types |
| D3 | PDF in PG large objects, served via LO seek for Range | bytea (1 GB limit, loads whole value); file store | Required by R11.2; LO streams in chunks. Cost: LO needs transactions, explicit unlink (`lo_manage`), backups include ~40 GB |
| D4 | Local files only as cache (`PdfLocalCopy`, extraction temp files) | keep PDFs on disk | Requirement; PDFBox needs random access. Cost: first processing after cache loss re-materialises the PDF |
| D5 | Persist citation snapshots + highlight rectangles | resolve citations live from chunks | Links survive re-indexing and cache loss (R11.6). Cost: denormalised data, extraction must be deterministic per `extractor_version` |
| D6 | Highlight geometry computed by re-extracting a page on demand, not stored for all pages | store word boxes for every page | Saves several GB for a 40 GB library. Cost: needs the local copy for ad-hoc highlights (cheap: one page) |
| D7 | Durable job table with stage SPI (one stage definition, two execution modes) | Spring Batch, JobRunr, a message broker | Sync/batch is a domain concept here; a table is visible, restart-safe and testable. Cost: own small scheduler code |
| D8 | Vendor-neutral citation markers `[Pn]` | Anthropic native citations | Works across Anthropic/OpenAI/stub; coexists with structured output for COMPARE. Cost: we must narrow spans ourselves (sentence matching) |
| D9 | Hybrid retrieval (pgvector + PG FTS, RRF) in PostgreSQL | external vector DB / search engine; Spring AI `PgVectorStore` | All data in PG (R11.3); multi-space embeddings and scope filters need custom schema that `PgVectorStore` does not model. Cost: own SQL |
| D10 | Embedding spaces side by side, explicit activation + backfill | single embedding column, re-embed in place | Switching vendors is "additional indexing" without downtime; can compare. Cost: storage per space, per-space partial indexes |
| D11 | Prompts read from a bind-mounted resources dir with hash-based revisions | DB-stored prompts; classpath-only | Satisfies "files in resources, no recompiling"; revisions make edits auditable even without version bumps. Cost: a mount in compose; invalid edits must be handled gracefully |
| D12 | Vendor substitution for unavailable vendors (Jev → OpenAI) | fail when Jev missing | App runnable now with two keys; substitution is visible in logs/UI and can be switched off |
| D13 | Concepts/positions extracted at index time; conflicts/alternatives synthesised on demand | precompute all pairwise conflicts | Precomputing pairwise conflicts is O(n²) model calls; extraction-time statements make on-demand synthesis cheap and well-cited |
| D14 | Smart collection = saved `CatalogCriteria`, evaluated at read time | materialised membership | Membership always follows matching books (R6.8); no sync bugs. Cost: evaluation per view (cheap at this scale) |
| D15 | Separate nginx UI container | serve UI from Spring Boot static resources | Clean front/back separation, matches repo layout, SSE proxying is explicit. Cost: one more container |
| D16 | Latest GA Boot 4.2.0 / Spring AI 2.1.0 (9 days old) | Boot 4.1.3 / Spring AI 2.0.3 | Aligned pair, longest support window; fallback documented in step 1 |

---

## 14. Open questions / assumptions (owner to confirm)

1. **"Jev"** is unknown. Assumed: an OpenAI-compatible Chat Completions API (base URL + bearer key), no batch API.
   Until credentials exist, classification prompts declaring `vendor: jev` run on `openai/gpt-5.4-mini` via visible
   substitution. Please confirm the vendor and its API.
2. **Voyage**: a key is available (`PL_VOYAGE_API_KEY`, verified live: `voyage-4` returns 1024 dimensions), so the default
   embedding space is Voyage `voyage-4`. Switching to OpenAI `text-embedding-3-small` (and back) is an explicit
   activation that triggers additional indexing of all books; without the key the app falls back to the OpenAI space.
3. **Temperature**: current Anthropic models reject it and many OpenAI reasoning models ignore it. Assumed acceptable
   that the temperature control is enabled only for models that support it (shown greyed otherwise).
4. **200 MB** interpreted as 200 MiB = 209,715,200 bytes (configurable). Confirm.
5. **Synchronous semantics**: catalog processing blocks the upload request until catalog-ready; "synchronous indexing"
   runs immediately via online calls in the background (not inside the request). Confirm.
6. **Scanned PDFs** (no text layer): catalogued (cover, model identification from the cover image) but marked
   `NO_TEXT_LAYER`, not chat-ready. OCR is out of scope unless requested.
7. **Duplicates**: an upload with an existing SHA-256 is rejected with a link to the existing book.
8. **Encrypted PDFs** requiring a user password are ineligible; owner-password-only (permissions) PDFs are accepted.
9. **Excerpt "where permitted"**: per-book `ExcerptPolicy` (default ≤ 400 characters). Confirm the default.
10. **Explanation language** for foreign-language material: a user setting (default English).
11. **Category depth**: two levels (category → subcategory). Confirm deeper nesting is not needed.
12. **Reading statuses**: `UNREAD, WANT_TO_READ, READING, FINISHED, ABANDONED`.
13. **Book deletion / metadata editing**: metadata editing is included (needed to correct identification); deletion is
    not in the requirements and is not planned — confirm.
14. **Default models** (`claude-opus-5-5` answers, `claude-haiku-5-5` extraction, `gpt-5.4-mini` classification
    fallback) and their cost are acceptable; batch indexing recommended for the 40 GB backfill.
15. **Network exposure**: the UI port is bound to `127.0.0.1` only (no auth by design).
