# Personal Library — Delivery Steps

Ordered plan for developer agents. Read [architecture.md](architecture.md) first; each step below is meant to be
implemented by a fresh developer who reads only `architecture.md`, that step's entry and the existing code.
Requirement IDs (`R…`) are defined in the [traceability table](#requirement-traceability) at the end.

## Conventions for every step

**Definition of done (applies to every step, in addition to the step's own acceptance criteria):**

1. Build and all tests are green:
   - Service: `cd personal-library-service; .\gradlew.bat check` (includes unit, Modulith verification, Testcontainers
     integration tests, prompt contract tests, `largeFileTest` once it exists). No test may need a live API key — the
     `stub` vendor is used.
   - UI (each shell session first prepends Node 26, the PATH default is Node 22):
     ```powershell
     $env:Path = "D:\development\tools\node\node-v26.13.1;$env:Path"; node -v   # v26.13.1
     cd personal-library-ui; npm ci; npm run check; npm test
     ```
     (`npm run check` = `tsc --noEmit` + ESLint + `api:check`.)
   - Stack: `cd personal-library-application; docker compose up -d --build` → `http://localhost:8080` opens the
     library; `docker compose ps` shows all services healthy.
2. The app is runnable after the step (no half-wired UI; unfinished features are absent, not broken).
3. Documentation updated per `.claude/rules/documentation.md`: implemented facts only, small topic files under
   `<part>/documentation/<area>/`, each listed in that part's `documentation/index.md` with a "read when" hint, relative
   links resolve. Never mention planned work or link to `delivery/`. Each step names the topic files it must create or
   update.
4. New common processes (commands, scripts) go into the repo `CLAUDE.md`.
5. If the generated OpenAPI schema changed: regenerate UI types (`npm run api:generate`) and commit `src/api/schema.ts`.
6. One commit (or a small series) per step, message `Step NN: <title>`.

**Testing conventions:** service integration tests extend a shared `AbstractIntegrationTest` (singleton
`pgvector/pgvector:0.8.7-pg18` Testcontainer with `@ServiceConnection`, `stub` model profile, temp cache dir). PDFs come
from `TestPdfFactory` (generated, never committed binaries). UI tests use MSW handlers typed from `schema.ts`.
Playwright specs live in `personal-library-ui/e2e/` and run against `compose.e2e.yaml` via
`personal-library-application/scripts/e2e.ps1` (added in step 1, extended by later steps).

---

## Step 01 — Walking skeleton

**Goal:** service + UI + Postgres running end to end in Compose, with the build, test and doc scaffolding every later
step relies on.

**In scope**
- `personal-library-service`: Gradle wrapper 9.9.3 (Kotlin DSL, `gradle/libs.versions.toml`, Java toolchain 25),
  Spring Boot 4.2.0, Spring AI BOM 2.1.0 (imported only), Spring Modulith 2.2.0, Flyway, Spring Data JDBC, springdoc,
  Actuator. Base package `com.personallibrary` with empty module packages from architecture §4.2 and `shared`
  (UUIDv7 ids, problem+json error handler). Flyway `V1__extensions.sql` (`vector`, `lo`, `pg_trgm`, `unaccent`).
  `GET /api/system/info` (app version, DB version, pgvector version). Profiles: `local`, `stub`.
  `AbstractIntegrationTest` with Testcontainers 2.0.5. Dockerfile (multi-stage, `eclipse-temurin:25-jdk` →
  `eclipse-temurin:25-jre`, non-root).
- `personal-library-ui`: Vite 8.4 + React 19.3 + TS 7.0.2 + Mantine 9.8 + React Router 8.5 + TanStack Query 5.
  `package.json` `engines.node: ">=26.13.1 <27"`, `.npmrc` `engine-strict=true`, `.node-version` and `.nvmrc` =
  `26.13.1`. App shell with sidebar placeholders; Library route `/` shows an empty-state ("No books yet") and a footer
  with `/api/system/info` data. `npm run api:generate` from the service's OpenAPI JSON (written by a service test
  `OpenApiSpecExportTest` to `personal-library-service/build/openapi.json`), `api:check`. Vitest + Testing Library +
  MSW set up. Dockerfile (`node:26.13.1-alpine` build → `nginx:1.30.8-alpine`), `nginx.conf` with SPA fallback,
  `/api` + `/v3` proxy, `proxy_buffering off`, `client_max_body_size 210m`.
  If typescript-eslint rejects TS 7, fall back to TS 6.0.3 and record it in UI docs.
- `personal-library-application`: `compose.yaml` (postgres with bind mount `${PL_DATA_DIR:-../../personal-library-data}/postgres:/var/lib/postgresql`,
  service, ui on `127.0.0.1:${PL_HTTP_PORT:-8080}`, postgres dev port `127.0.0.1:55432`, named volume `pl-cache`),
  healthchecks, `.env.example` (all variables from architecture §11), `compose.e2e.yaml`, scripts `up.ps1`,
  `recreate.ps1 [-WipeCache]`, `e2e.ps1 [-NodeHome]` (prepends Node 26, brings up the e2e stack, runs Playwright,
  tears down). Playwright 1.65 config + one smoke spec (library page renders, system info visible).
- Repo `CLAUDE.md`: build/test/run commands including the Node 26 PATH prefix.
- Confirm the dependency set resolves and starts; otherwise apply the documented fallback (Boot 4.1.3 / Spring AI 2.0.3).

**Out of scope:** any domain feature.

**Requirements:** R0.2 (opens into library, no sign-in), R1.1, R1.2, R1.3, R11.1 (stack), R11.4 (DB volume on host).

**Acceptance criteria**
- Tests: `SystemInfoIT` (endpoint returns pgvector version from the Testcontainer), `ModularityTest`
  (`ApplicationModules.verify()`), `OpenApiSpecExportTest`; UI `App.test.tsx` (renders empty library with MSW);
  Playwright `smoke.spec.ts`.
- Verify: DoD commands; `.\scripts\up.ps1` then open `http://localhost:8080`; `docker compose down; docker compose up -d`
  keeps data (create a marker row via psql in the container, check it survives); `.\scripts\e2e.ps1` passes.
- `node -v` check documented; running `npm ci` with Node 22 fails with an engine error.

**Docs:** service `documentation/index.md` + `build/build-and-run.md`, `architecture/modules.md`; UI `index.md` +
`build/toolchain.md` (Node 26 requirement), `structure.md`; application `index.md` + `compose/topology.md`,
`compose/data-and-volumes.md`.

**Depends on:** —

---

## Step 02 — Book upload, eligibility and PDF storage

**Goal:** upload an eligible PDF into a PostgreSQL large object, reject ineligible files, list uploaded books, download
the original — all streamed.

**In scope**
- `storage`: `pdf_blob` table + `lo_manage` trigger; `PdfBlobStore` (write from stream with SHA-256 + byte counting
  + limit abort; read full stream; read range via LO seek); `CacheDirectory` + `PdfLocalCopy` (materialise from LO,
  LRU by size budget, safe to delete anytime).
- `catalog`: minimal `Book` aggregate (id, pdf file info, page count, original filename, `indexing_status`
  placeholder), `UploadService` with eligibility (`%PDF-` magic + content type, ≤ 209,715,200 bytes, ≤ 2000 pages,
  not user-password encrypted, not duplicate SHA-256) — all limits configurable, inclusive. PDFBox 3.0.8 opens the
  local copy with temp-file-only cache. Whole upload in one transaction; rejection rolls back the LO.
- API: `POST /api/books` (multipart), `GET /api/books` (simple list), `GET /api/books/{id}`,
  `GET /api/books/{id}/file` (Range, ETag, `?download=true` → attachment). Problem codes from architecture §9.
- UI: Upload dialog (file only for now) with progress and readable rejection messages; library shows a plain list of
  uploaded books (filename, pages, size) with a Download action.
- Gradle `largeFileTest` task (`maxHeapSize = 256m`), wired into `check`.

**Out of scope:** cover, metadata, processing, catalog readiness (books appear immediately in this step; step 03
introduces catalog readiness).

**Requirements:** R2.1, R2.2, R2.3, R2.4, R4.4 (download), R11.2, R11.5 (cache disposable).

**Acceptance criteria**
- Unit: `EligibilityPolicyTest` (boundaries: exactly 209,715,200 bytes OK, +1 rejected; 2000 pages OK, 2001 rejected;
  non-PDF; encrypted with user password rejected; owner-password-only accepted).
- Integration: `UploadIT` (stores LO, sha256 and size match, list/get), `DuplicateUploadIT`, `RejectedUploadLeavesNoLargeObjectIT`
  (count of `pg_largeobject_metadata` unchanged), `DownloadRangeIT` (full download byte-identical; `Range: bytes=…`
  returns 206 with correct bytes), `DownloadWithEmptyCacheIT` (cache dir deleted → download still works).
- `largeFileTest`: `ExactLimitUploadIT` uploads a generated exactly-200-MiB PDF and a 2000-page PDF under 256 MB heap;
  the +1-byte and 2001-page variants are rejected.
- UI: `UploadDialog.test.tsx` (success, each rejection code shows its message).
- Verify: DoD commands; upload a real PDF through `http://localhost:8080`, download it, compare hashes
  (`Get-FileHash`).

**Docs:** service `storage/pdf-large-objects.md`, `storage/cache.md`, `catalog/upload-eligibility.md`; UI
`features/upload.md`.

**Depends on:** 01

---

## Step 03 — Model layer: vendors, prompts, gateway, call log

**Goal:** a vendor-agnostic, fully logged model layer with file-based prompts, usable by later steps; runnable with only
Anthropic + OpenAI keys; tests use the stub.

**In scope**
- `model` module per architecture §8: `VendorRegistry` (anthropic, openai, jev as OpenAI-compatible adapter with
  configurable base URL, stub; voyage embeddings arrive in step 08), Spring AI auto-config disabled, clients built only when keys
  exist; `ModelCatalog` with capabilities (effort levels, temperature support, structured output, tools);
  substitution rules (`jev → openai/gpt-5.4-mini` by default, `strict-vendors` switch).
- `PromptRepository`: Markdown + YAML frontmatter (`id, version, role, vendor, model, effort, max-tokens,
  output-schema, variables`), JMustache rendering, reads `PL_PROMPTS_DIR` with classpath fallback, hash check per use
  (hot reload), invalid edit keeps last valid revision and reports error; `prompt_revision` table.
- `LlmGateway` (`complete`, `stream`, `withTools`), `EmbeddingGateway` (`embed`), `BatchGateway` interface (stub
  implementation only here; real vendors in step 09). Effort mapping (Anthropic `output_config.effort`, OpenAI
  `reasoning_effort`), temperature only when supported (else recorded in `parameters.ignored`), structured output via
  JSON schema.
- `llm_call` table and `LlmCallLog` written by the gateway for every call (online, stream, embeddings, batch items),
  with trace ids (`TraceContext`), token usage, latency, requested vs effective vendor/model, prompt revision.
- Stub vendor: `StubResponder` registry keyed by prompt id; deterministic hashed embeddings; prompt contract test
  requires a responder for every prompt.
- A first real prompt `system/ping.md` (used by a "Test model" button) so the layer is exercisable.
- API: `GET /api/models`, `GET /api/prompts`, `GET /api/prompts/{id}/revisions`, `GET /api/llm-calls` (filters: purpose,
  prompt, vendor, model, book, conversation, trace, status, date), `GET /api/llm-calls/{id}`, `POST /api/models/test`.
- UI: `/system/llm-calls` list + detail (request, response, tokens, trace, prompt id + version, link to revision,
  substitution badge), `/settings` "Models" panel (vendor availability, substitutions, test button), prompt registry
  list with validation errors.
- Compose: bind-mount `personal-library-service/src/main/resources/prompts` to `/app/prompts` (read-only),
  `PL_PROMPTS_DIR=/app/prompts`; `PL_MODEL_PROFILE=stub` supported.
- Opt-in `liveTest` Gradle task (tag `live`): ping per configured vendor; skipped when keys are absent.

**Out of scope:** batch vendors (step 09), the Voyage adapter and embedding spaces (step 08), space switching (step 21).

**Requirements:** R11.1 (Spring AI), R12.1 (provider roles, Jev slot), R12.2 (OpenAI switch for generation and
classification), R12.3, R12.4, R12.5, R12.6, R12.7.

**Acceptance criteria**
- Unit: `PromptFrontmatterParserTest`, `PromptRenderingTest` (undeclared variable fails), `VendorResolutionTest`
  (override > frontmatter > substitution; strict mode fails), `EffortAndTemperatureMappingTest`.
- Integration: `PromptHotReloadIT` (edit a prompt file in a temp `PL_PROMPTS_DIR` → next call uses new body and new
  `prompt_revision`; invalid edit keeps previous), `LlmCallLogIT` (complete/stream/embed each write one row with tokens,
  trace id, prompt revision), `MissingKeysStartupIT` (no keys → app starts, `/api/models` shows unavailable vendors),
  `PromptContractTest`.
- UI: `LlmCallList.test.tsx`, `LlmCallDetail.test.tsx`.
- Verify: with real keys in `.env`, `docker compose up -d --build`, press "Test model" for anthropic and openai in
  Settings, see two rows in Model calls with tokens; edit `prompts/system/ping.md` on the host (bump `version`), test
  again without rebuilding → new version shown.

**Docs:** service `model/vendors-and-substitution.md`, `model/prompts.md` (format, location, hot reload, how to add a
prompt), `model/llm-call-log.md`, `model/stub-vendor.md`; UI `features/system-llm-calls.md`; application
`compose/configuration.md` (keys, model profile, prompts mount).

**Depends on:** 01

---

## Step 04 — Catalog-ready processing: cover, identification, catalog grid

**Goal:** after upload a book is synchronously catalog-ready: cover, identifying details (user-supplied or
model-identified), visible in a cover grid.

**In scope**
- Upload metadata part: title, authors, TOC PDF page range(s), custom tags, indexing mode (`SYNC|BATCH`; stored in
  `IndexingPlan`, used from step 06).
- Local extraction without LLM: PDF info dictionary, page labels presence, outline presence, text of first 6 and last
  4 pages; render page 1 → cover (PNG/WebP, e.g. 600 px) + thumbnail (200 px) into `book_image`.
- `catalog/identify-book.md` prompt (vendor anthropic, `claude-haiku-5-5`, structured output: title, subtitle, authors,
  edition, publisher, year, isbn, language, description). Called only for fields not supplied; skipped entirely when
  title and author are supplied. Cover image passed when the text layer is empty. Field provenance stored.
- `Author` aggregate + `book_author`; `book_card` read model; `catalogReadyAt`; `BookCatalogued` event (Modulith
  event publication registry) — no listener yet beyond a log.
- `PATCH /api/books/{id}` for metadata correction (provenance becomes USER). User tags stored as `BookTag(source=USER)`
  (tag tables created here, organisation features in step 10).
- API: `GET /api/books/{id}/cover?size=`; `GET /api/books` returns catalog-ready books only.
- UI: upload dialog gains metadata fields (title, authors, TOC pages, tags, indexing mode); library becomes a cover grid
  (`BookCover`, title, authors, `ReadinessBadge` "Catalogued / indexing pending"); Book page `/books/:id` with metadata
  (editable), cover, tags, download.

**Out of scope:** reader (05), indexing (06+), search/filters (10).

**Requirements:** R2.5, R3.1, R3.2, R3.3 (user tags captured), R3.4 (processing starts at once, local extraction),
R4.1, R4.2, R5.2 (catalog entry while indexing pending), R6.1, R11.3 (covers in PG).

**Acceptance criteria**
- Unit: `IdentificationMergeTest` (user fields never overwritten; skip rule).
- Integration: `CatalogReadyUploadIT` (upload returns 201 with cover + stub-identified metadata; `llm_call` row with
  purpose `IDENTIFY_BOOK`), `UserSuppliedMetadataSkipsModelIT` (no `llm_call` row), `CoverEndpointIT`,
  `BookCataloguedEventIT` (event publication completed).
- UI: `LibraryGrid.test.tsx`, `UploadDialogMetadata.test.tsx`, `BookPage.test.tsx`.
- Playwright: `catalog.spec.ts` — upload a sample PDF with title/author, cover appears in the grid.
- Verify: upload a real book via UI with `PL_MODEL_PROFILE=default`; cover and identified title/author appear; Model
  calls shows the identification call.

**Docs:** service `catalog/book-aggregate.md`, `catalog/catalog-ready-processing.md`; UI `features/library-grid.md`,
`features/book-page.md`.

**Depends on:** 02, 03

---

## Step 05 — Integrated reader

**Goal:** open any catalogued book in an integrated pdf.js reader with stable deep links.

**In scope**
- UI `reader` feature with pdfjs-dist 6.5: streams `/api/books/{id}/file` via Range, page navigation, zoom, text layer,
  page indicator showing PDF page and printed label ("p. xii · PDF 14") from `GET /api/books/{id}/pages`, outline
  sidebar from the PDF outline when present (pdf.js), download button. Route
  `/books/:bookId/read?page=N` (deep link opens page N). Highlight overlay component accepting normalised rectangles
  (exercised with a test fixture here; real highlights arrive in step 14).
- Service: `GET /api/books/{id}/pages` returns page labels from `/PageLabels` (local, no LLM; full label inference
  comes in step 06 and replaces the source transparently).
- "Read" action on cover grid and book page.

**Out of scope:** printed-page inference, TOC-derived navigation (07), highlights from citations (14).

**Requirements:** R4.3, R10.6 (both numbers displayed — foundation).

**Acceptance criteria**
- Integration: `PageLabelsEndpointIT` (fixture with roman + arabic labels).
- UI: `ReaderPageIndicator.test.tsx`, `HighlightOverlay.test.tsx` (rect scaling for rotated/zoomed pages), deep-link
  test for `?page=`.
- Playwright: `reader.spec.ts` — open sample book at `?page=5`, page 5 rendered, indicator shows label.
- Verify: open a 200 MB book in the stack; first page appears without downloading the whole file (DevTools shows 206
  responses).

**Docs:** UI `features/reader.md`; service `catalog/file-streaming.md` (Range semantics for the reader).

**Depends on:** 04

---

## Step 06 — Processing pipeline and local text extraction

**Goal:** durable stage pipeline started on `BookCatalogued`, running the local (no-LLM) stages: text, printed page
labels, TOC location.

**In scope**
- `processing` job engine (architecture §5.2): `processing_job` table, `SKIP LOCKED` workers, leases, retries,
  restart recovery, stage SPI (`prepare / runOnline / toBatchRequests / applyBatchResults`), per-book status
  aggregation into `Book.indexingStatus`.
- Stages: `EXTRACT_TEXT` (`book_page` with global char offsets, deterministic settings, `extractor_version`,
  `NO_TEXT_LAYER` detection), `PAGE_LABELS` (PDF labels → header/footer number fitting → none; `label_source`),
  `TOC_LOCATE` (user range wins; else outline usable; else front/back page scoring).
- `GET /api/books/{id}/processing` (stage list with status, timings, errors); `GET /api/books/{id}/pages` now serves
  inferred labels.
- UI: book page "Processing" panel (stage list, live polling), readiness badge shows progress.

**Out of scope:** model stages (07+), batch execution (09).

**Requirements:** R2.6 (TOC at front or back located), R3.4 (extract everything available without a model),
R11.3 (extracted text in PG).

**Acceptance criteria**
- Unit: `PrintedPageFitterTest` (offset runs, roman numerals, gaps), `TocPageScorerTest` (front, back, none),
  `TextExtractionDeterminismTest` (same offsets twice).
- Integration: `PipelineRunsLocalStagesIT` (upload → jobs complete → pages stored), `TocAtBackDetectedIT`,
  `UserTocPagesOverrideIT`, `JobRecoveryIT` (expired lease is retaken), `NoTextLayerIT`.
- UI: `ProcessingPanel.test.tsx`.
- Verify: upload a real book; processing panel shows stages completing; reader indicator shows inferred printed pages
  for a PDF without `/PageLabels`.

**Docs:** service `processing/pipeline-and-jobs.md` (how to add a stage), `processing/text-extraction.md`,
`processing/printed-pages.md`, `processing/toc-location.md`; UI `features/book-processing.md`.

**Depends on:** 04 (05 recommended)

---

## Step 07 — TOC parsing and section tree

**Goal:** chapters and sections the TOC lists are found and navigable in the reader.

**In scope**
- `TOC_PARSE` stage with prompt `processing/toc-parse.md` (generation role, `claude-haiku-5-5`, structured output:
  entries with title, level, printed page label) — online execution only here; skipped when the outline is used.
- `SECTION_MAP` stage: printed → PDF page via labels or offset fit, heading refinement, `section` tree with char
  ranges, fallbacks (outline, font-size headings, synthetic sections).
- `GET /api/books/{id}/sections`.
- UI: reader TOC sidebar from sections (click → page), book page TOC list with printed and PDF pages.

**Out of scope:** chunking (08).

**Requirements:** R2.6, R3.1/R3.2 (user TOC pages used, model not asked to find them).

**Acceptance criteria**
- Unit: `SectionMapperTest` (TOC at back with offset, missing labels, nested levels, fallbacks).
- Integration: `TocParseStageIT` (stub responder parses fixture TOC; `llm_call` row), `OutlineFallbackIT`,
  `SectionTreeForTocAtBackIT`.
- UI: `TocSidebar.test.tsx`.
- Playwright: `toc.spec.ts` — fixture with TOC at back; click chapter 3 in sidebar → reader shows its first page.
- Verify: real book with TOC at the back; sidebar chapters jump correctly.

**Docs:** service `processing/toc-and-sections.md`; UI `features/reader.md` (TOC section).

**Depends on:** 06, 03

---

## Step 08 — Chunking, embeddings and chat readiness (sync indexing)

**Goal:** section-bounded chunks with embeddings and full-text vectors; the book becomes "ready for chat" in sync mode.

**In scope**
- `CHUNK` stage (≈700 tokens, 15 % overlap within a section, never across sections, heading path, page range).
- Voyage `EmbeddingModel` adapter (`RestClient`, `input_type` document/query, batching, retries, usage logging;
  key `PL_VOYAGE_API_KEY`).
- `embedding_space` registry from config with the default space `voyage/voyage-4` (1024 d), the alternative
  `openai/text-embedding-3-small` (also the fallback while `PL_VOYAGE_API_KEY` is absent) and a `stub` space under the
  stub profile; per-space partial HNSW index creation; `chunk_embedding`; `book_embedding_state`.
- `EMBED` stage (online, batched requests of N texts) → `chatReadyAt`.
- Stage `CLASSIFY` etc. not yet: the run ends after EMBED in this step.
- UI: readiness badge "Ready for chat" with timestamp; book page shows chunk count and active embedding space.

**Out of scope:** retrieval API (12), batch path (09), space switching (21).

**Requirements:** R2.7, R5.1 (sync choice), R5.3 (chat availability visible), R11.3 (chunks, embeddings),
R12.2 (OpenAI embeddings).

**Acceptance criteria**
- Unit: `SectionBoundedChunkerTest` (no chunk crosses sections; offsets/pages correct; tiny sections).
- Unit: `VoyageRequestMappingTest` (WireMock-free: request body/headers built correctly).
- Integration: `SyncIndexingIT` (upload in SYNC → chatReadyAt set; embeddings in active space; `llm_call` rows of mode
  EMBEDDING), `EmbeddingSpaceIndexIT` (partial HNSW index exists and is used by `EXPLAIN`).
- UI: `ReadinessBadge.test.tsx`.
- Verify: upload real book in SYNC with the Voyage key (and again after the OpenAI fallback space is selected); badge turns "Ready for chat"; Model calls shows embedding calls.

**Docs:** service `processing/chunking.md`, `processing/embedding-spaces.md`; UI `shared/readiness.md`.

**Depends on:** 07

---

## Step 09 — Batch indexing path

**Goal:** the owner can choose batch indexing; model stages are submitted to vendor batch APIs and the book becomes
ready when results arrive.

**In scope**
- `BatchGateway` implementations: Anthropic Message Batches (`anthropic-java` client from Spring AI's dependency),
  OpenAI Batch API (JSONL upload + batch, chat and embeddings, `openai-java`), stub (simulated latency).
  `model_batch` table, `BatchPoller`, per-item `llm_call` rows (status SUBMITTED → SUCCEEDED/ERRORED) keyed by
  `custom_id`; results matched by id, never by position; partial failures retried online.
- Stage SPI used in BATCH mode for `TOC_PARSE` and `EMBED` (Voyage/Jev online fallback documented).
- `POST /api/books/{id}/indexing {mode}` to switch mode for not-yet-submitted stages.
- UI: processing panel shows "Awaiting batch (submitted 12:04, vendor anthropic)"; library badge "Indexing pending
  (batch)".

**Requirements:** R5.1 (batch choice), R5.2, R5.3.

**Acceptance criteria**
- Integration: `BatchIndexingIT` (stub latency → book catalog-ready and readable while `AWAITING_BATCH`; after poll →
  chat-ready), `BatchResultMatchingIT` (out-of-order results), `BatchPartialFailureIT`, `SwitchModeIT`.
- Unit: `AnthropicBatchRequestMapperTest`, `OpenAiBatchJsonlMapperTest` (request shapes, no network).
- Playwright: `batch-indexing.spec.ts` — upload with BATCH, reader opens while pending, badge flips to ready.
- Verify (live, optional): upload a small real book in BATCH with real keys; batch IDs visible in Model calls; ready
  within the vendor's batch window.

**Docs:** service `model/batch.md`, `processing/pipeline-and-jobs.md` (batch mode section); UI
`features/book-processing.md`.

**Depends on:** 08

---

## Step 10 — Library organisation and catalog search

**Goal:** browse, search and organise the library: favourites, reading status, tags (user + model), categories and
subcategories, authors.

**In scope**
- `organization`: `ReadingState`, tags CRUD + book tags, two-level `Category` tree + book categories.
- `CLASSIFY` stage (classification role prompt `knowledge/classify-book.md`, `vendor: jev` → substituted): model tags
  (source MODEL, kept alongside user tags) and category suggestions; runs in SYNC or BATCH.
- `CatalogCriteria` (text, author, tags, categories, reading status, favourite, language, year range, readiness) and
  `GET /api/books?criteria` over `book_card` (FTS + trigram on title/author); `book_card` kept current by event
  listeners.
- Authors: `GET /api/authors` (with counts), `GET /api/authors/{id}`.
- UI: search bar + filter drawer (criteria editor), favourite toggle, reading-status menu, tag editor (user vs model
  tags distinguished, model tags removable), category tree editor and browse `/categories/:id`, author browser
  `/authors`.

**Requirements:** R3.3, R6.2, R6.3, R6.5, R6.6.

**Acceptance criteria**
- Unit: `CategoryDepthTest`, `CatalogCriteriaSqlTest`.
- Integration: `CatalogSearchIT` (text, fuzzy title, filters), `ClassifyStageIT` (model tags + user tags coexist; user
  removal of model tag sticks on re-run), `AuthorBrowseIT`.
- UI: `CriteriaEditor.test.tsx`, `TagEditor.test.tsx`, `CategoryTree.test.tsx`.
- Playwright: `organize.spec.ts` — favourite, set READING, add tag, assign subcategory, filter by it.

**Docs:** service `organization/tags-categories.md`, `organization/reading-state.md`, `catalog/catalog-search.md`;
UI `features/organization.md`, `features/search.md`.

**Depends on:** 09 (classification in both modes), 04

---

## Step 11 — Collections and smart collections

**Goal:** manual collections (a book in many) and smart collections whose membership follows saved criteria.

**In scope**
- `Collection` aggregate (`MANUAL`, `SMART` with `CatalogCriteria`), CRUD, ordered membership, read-time evaluation.
- UI: sidebar collections section, add-to-collection menu (multi-select) on cover and book page, `/collections/:id`,
  "Save search as smart collection" from the library search.

**Requirements:** R6.7, R6.8.

**Acceptance criteria**
- Integration: `ManualCollectionsIT` (same book in four collections), `SmartCollectionFollowsBooksIT` (new matching book
  appears without touching the collection; untagging removes it).
- UI: `AddToCollectionMenu.test.tsx`, `SaveSmartCollection.test.tsx`.
- Playwright: `collections.spec.ts`.

**Docs:** service `organization/collections.md`; UI `features/collections.md`.

**Depends on:** 10

---

## Step 12 — Scopes and passage search

**Goal:** retrieve passages for any source scope with hybrid search; passages keep their place in the book.

**In scope**
- `retrieval`: `SourceScope` sealed type (section, book, selected books, collection, library), `ScopeResolver`
  (chat-ready books only, collections resolved now), `PassageSearch` (vector in ACTIVE space + lexical FTS, RRF,
  per-book quota, neighbour expansion, `hnsw.iterative_scan`), `RetrievalSettings`.
- `GET /api/books/{id}/highlight?start&end` via `HighlightService` (architecture §5.5).
- `POST /api/search/passages`.
- UI: "Search inside books" panel (scope picker shared component `ScopePicker`), results with heading path, printed +
  PDF page, "Open" → reader with `&hl=` highlight.

**Requirements:** R2.7, R7.3, R7.4, R7.5, R7.6, R7.7 (scope semantics), R10.5 (highlight mechanism).

**Acceptance criteria**
- Unit: `RrfFusionTest`, `ScopeResolverTest`, `HighlightRectMergeTest`.
- Integration: `ScopeEnforcementIT` (no result outside scope for each scope type), `HybridSearchIT` (lexical-only term
  found; semantic paraphrase found with stub embeddings), `HighlightServiceIT` (rects for a known phrase on a fixture
  page; works after cache wipe).
- UI: `ScopePicker.test.tsx`, `PassageResults.test.tsx`.
- Playwright: `passage-search.spec.ts` — search in a chapter scope, open result, highlight visible.

**Docs:** service `retrieval/scopes.md`, `retrieval/hybrid-search.md`, `processing/highlights.md`; UI
`features/passage-search.md`, `features/reader.md` (highlight).

**Depends on:** 08, 11

---

## Step 13 — Conversations with grounded answers and citations

**Goal:** ask questions in a conversation with independent source scope and grounding mode, choose model/effort/
temperature, and get streamed answers whose claims link to citations with full bibliographic detail.

**In scope**
- `conversation` aggregate + message tree tables (architecture §10), settings snapshot with resolved scope.
- `AnswerService` for intents `ANSWER` and `EXPLAIN` (plain language): prompts `answer/answer.md`,
  `answer/explain.md`, grounding prompts `answer/grounding-strict.md`, `-library-first.md`, `-general.md`; passage
  labelling; SSE streaming (`passages`, `delta`, `citation`, `done`, `error`) via `POST /api/conversations/{id}/messages`.
- Marker parsing, `<gk>` spans, strict-mode post-check + single repair pass, `Citation` construction with snapshots,
  gaps and `ExcerptPolicy`, highlight rectangles persisted at completion.
- `GET /api/citations/{id}`, `GET /api/conversations`, `GET /api/conversations/{id}`.
- `ModelSelection` validated against `ModelCatalog` (temperature only for supporting models).
- UI: `/conversations` list, conversation view, composer with `ScopePicker`, grounding mode selector, model + effort +
  temperature controls (temperature disabled with tooltip where unsupported), streaming rendering, inline citation
  chips (`CitationChip`: title, author, edition, chapter, section, "p. 23 · PDF p. 41", excerpt, gap notes), general
  knowledge spans labelled. Citation chip links to the reader route (highlight shown once step 14 lands — the route
  already opens the right page).
- Book selection for the "selected books" scope from library multi-select ("Ask about these books").

**Requirements:** R0.1, R7.1, R7.2, R7.3–R7.7 (in conversations), R7.8, R7.9, R7.10, R7.11, R8.1 (direct answer, plain
explanation), R10.1, R10.2, R10.3, R10.4, R10.6, R11.3 (conversations in PG).

**Acceptance criteria**
- Unit: `CitationMarkerParserTest` (unknown labels dropped, multiple markers, `<gk>`), `CitationGapTest`,
  `ExcerptPolicyTest`, `StrictModeCheckTest`.
- Integration: `AskQuestionIT` (SSE sequence; message + passages + citations persisted; `llm_call` rows linked to
  message and trace), `ScopeAndModeIndependenceIT` (selected-books × strict uses only those books; library × general
  marks gk), `StrictModeRepairIT`, `UnsupportedTemperatureIT` (recorded as ignored), `CitationSnapshotIT` (printed page
  vs PDF page for offset fixture: printed 23 ↔ PDF 41).
- UI: `Composer.test.tsx`, `StreamedAnswer.test.tsx` (SSE parser), `CitationChip.test.tsx`.
- Playwright: `ask.spec.ts` — ask in book scope, strict mode; citation chip shows both page numbers; clicking opens
  reader at PDF page.
- Verify (live): real keys, ask a question about a real book; Model calls shows prompt `answer/answer` version and model.

**Docs:** service `conversation/model.md`, `conversation/answering-and-grounding.md`, `conversation/citations.md`;
UI `features/conversations.md`, `features/citations.md`.

**Depends on:** 12, 03

---

## Step 14 — Citation → reader highlight, durable links

**Goal:** selecting a citation opens the cited PDF page with the supporting passage highlighted, and the same URL works
after container recreation with an empty cache.

**In scope**
- Reader reads `citation` param → `GET /api/citations/{id}` → persisted rectangles → overlay; scrolls passage into view;
  shows "p. 23 · PDF p. 41" and the citation card in a side panel.
- Fallback: citation without rectangles (legacy/failed) → computed on demand via highlight endpoint.
- `recreate.ps1 -WipeCache` documented as the recreation check.

**Requirements:** R10.5, R10.6, R11.5, R11.6.

**Acceptance criteria**
- Integration: `CitationLinkAfterCacheWipeIT` (delete cache dir + restart context → citation endpoint and file Range
  still serve).
- UI: `ReaderCitationHighlight.test.tsx`.
- Playwright: `citation-link.spec.ts` — follow citation → highlight visible on PDF page 41 (offset fixture) → run
  recreate with cache wipe (spec drives the script via a setup project) → same URL highlights again.

**Docs:** UI `features/reader.md` (citation links), application `compose/recreation.md`; service
`conversation/citations.md` (durability rule).

**Depends on:** 13

---

## Step 15 — Conversation history: reopen, follow-ups, branch, regenerate

**Goal:** conversations are reopenable trees; follow-ups keep context and scope; branching and regeneration with
different retrieval settings.

**In scope**
- Follow-up handling: history = path to parent; `answer/condense-query.md` rewrite (logged); scope respected (changing
  conversation scope applies to subsequent messages only, snapshot per message).
- `POST /api/messages/{id}/regenerate {settings}` (new ASSISTANT sibling), branching (USER message with earlier parent),
  `PUT /api/conversations/{id}/active-leaf`, title auto-generation (`conversation/title.md`) + rename.
- UI: branch switcher ("2 / 3") on messages, "Branch from here", "Regenerate…" dialog with retrieval settings (topK,
  per-book quota, search mode, neighbour expansion, rewrite) and model settings, conversation list with reopen.

**Requirements:** R7.12, R8.4.

**Acceptance criteria**
- Unit: `MessageTreeTest` (path, siblings, active leaf).
- Integration: `FollowUpRespectsScopeIT`, `RegenerateWithDifferentRetrievalIT` (different passages recorded, original
  kept), `BranchIT`.
- UI: `BranchSwitcher.test.tsx`, `RegenerateDialog.test.tsx`.
- Playwright: `conversation-tree.spec.ts` — reopen conversation after page reload, branch, regenerate.

**Docs:** service `conversation/model.md` (tree), UI `features/conversations.md`.

**Depends on:** 13

---

## Step 16 — Section summaries and research intents

**Goal:** summaries of section/chapter/book, foreign-language explanation in the reader's language, applying ideas to
the reader's problem, and multi-step research.

**In scope**
- `SUMMARIZE` stage (sync/batch): leaf section → chapter → book summaries with supporting chunk ids
  (`knowledge/summarize-section.md`, `knowledge/summarize-book.md`).
- Intents `SUMMARIZE` (scope section/chapter/book; uses summaries + supporting chunks; citations to chunks),
  `TRANSLATE_EXPLAIN` (user language from `user_settings`), `APPLY` (problem description), `RESEARCH` (tool loop:
  `search_passages`, `get_outline`, `read_passage`; ≤ 8 rounds; scope enforced in tools).
- Settings UI: explanation language. Composer: intent selector with intent-specific inputs.

**Requirements:** R8.1 (summaries), R8.2.

**Acceptance criteria**
- Integration: `SummarizeStageIT` (both modes), `SummaryIntentIT` (chapter summary cites chunks of that chapter only),
  `TranslateExplainIT` (prompt receives user language; fixture with German passage), `ResearchToolLoopIT` (stub
  scripted tool calls; out-of-scope book requests rejected; all tool passages labelled and citable), `ApplyIntentIT`.
- UI: `IntentSelector.test.tsx`.
- Playwright: `intents.spec.ts` (summary of a chapter shows citations).

**Docs:** service `knowledge/summaries.md`, `conversation/intents.md`; UI `features/conversations.md` (intents),
`features/settings.md`.

**Depends on:** 15, 09

---

## Step 17 — Author comparison with per-author evidence

**Goal:** compare authors with definitions, assumptions, limitations and disagreements attributed individually, and
inspect each author's evidence separately.

**In scope**
- Intent `COMPARE` (requires ≥ 2 books/authors in scope): per-book quota retrieval, prompt `answer/compare.md` with
  JSON schema output, validation that every item cites passages of its own author's book, stored in
  `message.structured` + citations.
- UI: comparison view — per-author columns (definitions, assumptions, limitations, positions), disagreement table
  linking each side's citations, per-author evidence panel (tabs) listing only that author's citations, each opening
  the reader.

**Requirements:** R7.2, R8.3, R10.7, R0.1.

**Acceptance criteria**
- Unit: `CompareResultValidatorTest` (cross-author citation rejected/reassigned).
- Integration: `CompareIT` (three selected books, strict mode, only their passages; structured result persisted).
- UI: `ComparisonView.test.tsx`, `EvidencePanel.test.tsx`.
- Playwright: `compare.spec.ts` — compare two sample books strict; open a citation from each author's panel.

**Docs:** service `conversation/comparison.md`; UI `features/comparison.md`.

**Depends on:** 16 (summaries optional input), 14

---

## Step 18 — Knowledge graph and references; discovery readiness

**Goal:** extract concepts, positions, relations and explicit work references during indexing; link them across the
library; mark books ready for discovery.

**In scope**
- `EXTRACT_KNOWLEDGE` stage (per section batch; `knowledge/extract-knowledge.md`, structured: concepts with mention kind
  and author statement, relations, work references with mention spans) in sync/batch.
- `LINK_KNOWLEDGE` stage: concept canonicalisation (concept embeddings + classification prompt
  `knowledge/merge-concepts.md`), reference resolution to owned books (title/author fuzzy + classification confirm).
- `OVERLAP` stage (local): chunk ANN against other discovery-ready books → `book_overlap`, `section_overlap` with
  topic labels (cheap classification prompt per top section pair) → `discoveryReadyAt`; recompute pairs when a new book
  becomes ready.
- API: `GET /api/books/{id}/references` (each with mention locations → reader links), cited-by, `GET /api/concepts/{id}`.
- UI: readiness badge "Ready for discovery"; book page "References" tab (referenced works, owned ones linked, each
  mention opens the reader at the mention).

**Requirements:** R5.3 (discovery availability), R9.2 (references point back), R11.3 (knowledge graph, denormalised
records).

**Acceptance criteria**
- Integration: `KnowledgeExtractionIT` (both modes), `ConceptCanonicalisationIT` (aliases across two books merge),
  `ReferenceResolutionIT` (fixture book B references fixture book A → resolved, mention page correct),
  `OverlapStageIT` (two books sharing a section have high section overlap; unrelated pair low), `DiscoveryReadyIT`.
- UI: `ReferencesTab.test.tsx`.
- Playwright: `references.spec.ts`.

**Docs:** service `knowledge/concept-graph.md`, `knowledge/references.md`, `knowledge/overlap.md`; UI
`features/book-page.md` (references).

**Depends on:** 16

---

## Step 19 — Discovery I: starting points and connections

**Goal:** find books covering a subject, prerequisites for a difficult topic, what to read next with a reason tied to
the question, and chapters discussing the same concept.

**In scope**
- `discovery` module + `discovery_run` persistence; citations of the same shape attached to runs.
- `subject-books` (aggregate chunk relevance + concept mentions per book, top passages), `prerequisites` (graph
  `PREREQUISITE_OF` + synthesis prompt with citations), `next-reads` (candidates not FINISHED, via concepts/overlap/
  retrieval; prompt gives a reason tied to the question, cites passages), concept chapters (sections across books
  mentioning a concept, grouped by book).
- UI `/discovery` tabs "Find a starting point" and "Trace connections"; "What should I read next?" also offered from a
  conversation (uses its question).

**Requirements:** R9.1, R9.2 (same-concept chapters).

**Acceptance criteria**
- Integration: `SubjectBooksIT`, `PrerequisitesIT`, `NextReadsIT` (reason references the question; finished books
  excluded), `ConceptChaptersIT`.
- UI: `DiscoveryStartingPoint.test.tsx`, `ConceptChapters.test.tsx`.
- Playwright: `discovery-start.spec.ts`.

**Docs:** service `discovery/starting-points.md`, `discovery/connections.md`; UI `features/discovery.md`.

**Depends on:** 18

---

## Step 20 — Discovery II: alternatives, conflicts, overlap, related books

**Goal:** compare approaches across books (alternative solutions, conflicting opinions with each author's passages),
assess overlap between books, and show related books in the catalog.

**In scope**
- `alternatives` and `conflicts` (retrieve per book around the problem/topic + concept statements; prompts with
  structured output grouping by author; each item with that author's passages and stated assumptions).
- Overlap view: `GET /api/discovery/overlap?bookA&bookB` (score, overlapping topics and section pairs with sample
  passages from each side); `GET /api/books/{id}/overlaps`.
- Related books: `GET /api/books/{id}/related` (overlap, shared concepts, references, same author/category — reason
  per item; before discovery readiness only author/category).
- UI: discovery tabs "Compare approaches" and "Assess overlap"; book page "Related books" and "Overlap" sections.

**Requirements:** R6.4, R9.3, R9.4.

**Acceptance criteria**
- Integration: `ConflictsIT` (fixture authors disagree; both sides with own passages), `AlternativesIT`,
  `OverlapViewIT`, `RelatedBooksIT` (reasons; works before discovery readiness).
- UI: `ConflictsView.test.tsx`, `OverlapView.test.tsx`, `RelatedBooks.test.tsx`.
- Playwright: `discovery-compare.spec.ts`.

**Docs:** service `discovery/compare-approaches.md`, `discovery/overlap-and-related.md`; UI `features/discovery.md`,
`features/book-page.md`.

**Depends on:** 19

---

## Step 21 — Requested providers: Jev classification, switching embedding spaces

**Goal:** the requested provider set (Anthropic / Jev / Voyage) works when credentials exist (Voyage is already the
default embedding vendor from step 08), and embedding vendors can be switched with additional indexing.

**In scope**
- Jev adapter finalised (OpenAI-compatible assumption; config `PL_JEV_BASE_URL`, `PL_JEV_API_KEY`, model); substitution
  disappears automatically when available.
- Embedding space switching: `POST /api/embedding-spaces/{key}/activate` → `BACKFILLING` (EMBED jobs for every book in
  the chosen mode, plus concept embeddings) → `ACTIVE` when complete; retrieval keeps using the previous space until
  then; per-book chat readiness per space. Settings UI "Embedding spaces" with progress and cost note.
- Live tests (tag `live`) for Voyage/Jev skipped without keys (`PL_VOYAGE_API_KEY`, `PL_JEV_*`).

**Requirements:** R12.1, R12.2 ("OpenAI embeddings with additional indexing" and back).

**Acceptance criteria**
- Unit: `JevAdapterConfigTest`.
- Integration: `EmbeddingSpaceSwitchIT` (stub space A → stub space B with different dimensions; retrieval uses A until
  backfill completes, then B; both indexes exist), `VendorAvailabilityIT` (setting Jev credentials removes
  substitution).
- UI: `EmbeddingSpaces.test.tsx`.
- Verify: Settings shows Voyage active and Jev "not configured" with its substitution; switching to the OpenAI space
  backfills and back again; without `PL_VOYAGE_API_KEY` the app runs on the OpenAI space.

**Docs:** service `model/vendors-and-substitution.md`, `processing/embedding-spaces.md` (switching recipe); UI
`features/settings.md`; application `compose/configuration.md`.

**Depends on:** 20 (any time after 09 technically; placed late to keep the core path first)

---

## Step 22 — Requirements end-to-end check

**Goal:** automate the requirements' example end-to-end check against the real compose stack, including container
recreation with an empty cache, and document the live-key variant.

**In scope**
- `./gradlew generateSamplePdfs` (if not already present): two synthetic books by different authors on service
  boundaries — book A with the contents **at the back** and printed-page offset; book B with TOC at front — written to
  `../personal-library-data/samples`.
- Playwright `e2e/requirements-e2e.spec.ts` in two phases, orchestrated by `scripts/e2e.ps1 -Scenario requirements`:
  - Phase 1: upload book A choosing **batch** indexing (stub batch latency 20 s); find its cover in the catalog; open
    it in the reader while the badge says indexing pending; wait until ready for chat; upload book B (sync); start a
    conversation with scope = selected books {A, B}, grounding = strict library, intent compare; assert answers cite
    both authors; follow one citation per author (reader opens the PDF page, highlight visible, printed + PDF page
    shown); save conversation URL and the two citation URLs to `e2e/.state/urls.json`.
  - Recreation: `docker compose -p pl-e2e down` (containers removed, data dir kept), remove the `pl-cache` volume,
    `up -d --wait`.
  - Phase 2: open the saved conversation URL (conversation and citations present), open both citation URLs → correct
    pages with highlights; download book A and compare SHA-256 with the uploaded file.
- `-Live` switch: same scenario with `PL_MODEL_PROFILE=default` and real Anthropic + OpenAI keys (batch via Anthropic
  Message Batches; may take longer — timeout configurable), for the owner's manual acceptance run.
- Final pass over all `documentation/` indexes for completeness and broken links (add a link check script
  `scripts/check-doc-links.ps1` and run it in the DoD).

**Requirements:** R13 (end-to-end check), and re-verifies R2.6, R4.2, R4.3, R5.1–R5.3, R7.5, R7.8, R10.5, R10.6,
R11.4–R11.6.

**Acceptance criteria**
- `.\scripts\e2e.ps1 -Scenario requirements` passes from a clean `../personal-library-data/e2e` (script wipes it first).
- Playwright report archived under `personal-library-ui/playwright-report/` (git-ignored).
- `.\scripts\check-doc-links.ps1` passes.
- Live run instructions documented and executed once by the owner (not part of the automated build).

**Docs:** application `testing/end-to-end-check.md` (stub and live variants, recreation semantics); UI
`testing/playwright.md`; repo `CLAUDE.md` (how to run the check).

**Depends on:** 01–21

---

## Requirement traceability

Requirement sentences from `personal-library-requirements.md`, paraphrased where long.

| ID | Requirement | Steps |
|---|---|---|
| R0.1 | Ask questions about my books, understand how different authors answer, open the passage behind each claim | 13, 14, 17, 22 |
| R0.2 | Runs locally for one reader; opens directly into the library without sign-in, accounts or roles | 01 (no auth, `/` = library), 04 |
| R1.1 | Front-end: TypeScript, React | 01 |
| R1.2 | Back-end: Java 25, Gradle Kotlin DSL, Spring Boot, PostgreSQL, Docker, Compose | 01 |
| R1.3 | Other technologies/libraries may be used to simplify | 01 (architecture §2) |
| R2.1 | Home library ≈ 40 GB of PDFs | 02 (LO storage, streaming), architecture §5.3/D6 |
| R2.2 | Upload a PDF of up to 2,000 pages and up to 200 MB | 02 |
| R2.3 | Both limits inclusive | 02 |
| R2.4 | Other formats and books exceeding either limit are ineligible | 02 |
| R2.5 | First PDF page supplies the cover | 04 |
| R2.6 | TOC at front or back lets me find the chapters it lists | 06, 07, 22 |
| R2.7 | TOC guides chunking along chapter/section boundaries; passages in search/chat retain their place | 08, 12, 13 |
| R3.1 | Can supply title, author and TOC PDF page numbers at upload | 04, 07 |
| R3.2 | Provided details are used; model discovery skipped for those fields | 04, 06, 07 |
| R3.3 | Custom tags alongside model-identified tags | 04, 10 |
| R3.4 | Processing starts immediately and extracts everything available without a language model | 04, 06 |
| R4.1 | Minimum model-assisted processing for a catalog entry always runs synchronously | 04 |
| R4.2 | Recognise the book by cover and identifying details | 04, 22 |
| R4.3 | Open it in the integrated reader | 05, 22 |
| R4.4 | Download the original PDF | 02, 05 |
| R5.1 | Choose synchronous or batch processing for remaining AI indexing | 04 (choice), 08, 09, 22 |
| R5.2 | Book appears in catalog while indexing is pending | 04, 09, 22 |
| R5.3 | I can tell when content is available for chat and discovery | 08, 09, 18, 22 |
| R6.1 | Browse covers | 04 |
| R6.2 | Search the catalog | 10 |
| R6.3 | Browse by author | 10 |
| R6.4 | Find related books | 20 |
| R6.5 | Mark favourites, track reading status, assign tags | 10 |
| R6.6 | Organise subjects into categories and subcategories | 10 |
| R6.7 | One book in several custom collections | 11 |
| R6.8 | Save search criteria as a smart collection whose membership follows matching books | 11 |
| R7.1 | Per conversation choose consultable books and use of general knowledge, independently | 13 |
| R7.2 | E.g. compare three selected books using only their evidence | 13, 17 |
| R7.3 | Scope: chapter or section | 12, 13 |
| R7.4 | Scope: one book | 12, 13 |
| R7.5 | Scope: selected books | 12, 13, 22 |
| R7.6 | Scope: collection | 12, 13 |
| R7.7 | Scope: entire library (all indexed books) | 12, 13 |
| R7.8 | Strict library: every substantive claim supported; say what the source establishes and where evidence ends | 13, 22 |
| R7.9 | Library-first: start from chosen books; identify general knowledge used | 13 |
| R7.10 | General assistant: general knowledge primary; book claims attributed to passages | 13 |
| R7.11 | In each mode select model, effort level and temperature | 03, 13 |
| R7.12 | Follow-ups retain conversation context and respect the source scope | 15 |
| R8.1 | Direct answer, plain-language explanation, summary of section/chapter/book | 13, 16 |
| R8.2 | Explain foreign-language material in my language; apply an idea to my problem; multi-step research | 16 |
| R8.3 | Comparing authors: definitions, assumptions, limitations, disagreements attributed individually | 17 |
| R8.4 | Reopen conversations, branch from an exchange, regenerate with different retrieval settings | 15 |
| R9.1 | Books covering a subject; prerequisite concepts; what to read next with a reason tied to my question | 19 |
| R9.2 | Chapters discussing the same concept; books an author explicitly references, pointing back to the mention | 18, 19 |
| R9.3 | Alternative solutions and conflicting opinions with each author's passages | 20 |
| R9.4 | Books with substantial shared content; which topics/chapters overlap | 18, 20 |
| R10.1 | Every substantive book-based answer links claims to supporting passages | 13 |
| R10.2 | Citation identifies title, author, edition, chapter, section, printed page, book page | 13 |
| R10.3 | Supporting excerpt where permitted | 13 |
| R10.4 | If the source lacks a detail, the citation identifies the gap | 13 |
| R10.5 | Selecting a citation opens the cited book page in the reader and highlights the passage | 12, 14, 22 |
| R10.6 | Both printed and book page shown; link opens the book page (printed 23 ↔ PDF 41) | 05, 13, 14, 22 |
| R10.7 | A comparison lets me inspect each author's evidence separately | 17 |
| R11.1 | Stack: TS/React, Java, Gradle Kotlin DSL, Spring Boot, Spring AI, PostgreSQL, Docker, Compose | 01, 03 |
| R11.2 | PostgreSQL holds the PDF as a large object plus info needed to process and download it | 02 |
| R11.3 | All durable data in PG: covers, text, chunks, embeddings, knowledge graph, denormalised records, organisation, conversations | 02, 04, 06, 08, 10, 11, 13, 18 |
| R11.4 | DB volume mapped to host; data survives container recreation | 01, 14, 22 |
| R11.5 | Local files outside the volume only disposable caches | 02, 14 |
| R11.6 | After recreation, existing download and citation URLs resolve even with an empty cache | 02, 14, 22 |
| R12.1 | Providers: Anthropic general, "Jev" classification, Voyage embeddings | 03, 10, 21 |
| R12.2 | Switch to OpenAI for generation/classification, and to OpenAI embeddings with additional indexing | 03, 08, 21 |
| R12.3 | All prompts are editable Markdown files in the resources directory | 03 |
| R12.4 | YAML frontmatter identifies prompt version, model and vendor | 03 |
| R12.5 | Revise a prompt or its configuration and use it without recompiling | 03 |
| R12.6 | A dedicated PG table records every LLM request, response, token usage and trace | 03, 09 |
| R12.7 | Examine an individual result and determine prompt version and model that produced it | 03 |
| R13 | End-to-end check: TOC-at-back book with batch indexing; find cover; read while pending; compare with second title in strict mode; follow a citation per author; reopen after container recreation; same links show highlighted passages | 22 |
