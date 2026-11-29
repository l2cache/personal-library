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
   (batch indexing, cheap models for extraction, a dedicated decision model for classification).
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
| Decision models | Spring AI Decision Model API: `spring-ai-systemone` (TypeSafe Jev), `spring-ai-openai` `OpenAiDecisionModel` (OpenAI Decisions API) | 2.1.0 (BOM-managed) | Built programmatically like the chat models; decision auto-configuration disabled (`spring.ai.model.decision=none`) |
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

| Role | Requested vendor (requirements) | Default model | Key / availability |
|---|---|---|---|
| generation (answers, summaries, knowledge extraction, TOC parsing, identification, tag proposals) | Anthropic | `claude-opus-5-5` for answers; `claude-haiku-5-5` for extraction-type prompts | `PL_ANTHROPIC_API_KEY` (verified) |
| classification (typed decisions: yes/no, choice among named options, rubric score — see §8.5 for the full list) | "Jev" = TypeSafe AI's decision model (vendor key `typesafe`) | `jev-1.14.0` (pinned; `jev-latest` currently resolves to it) | `PL_TYPESAFE_API_KEY` (verified). Only while it is absent are decisions substituted by `openai` / `gpt-6-luna` (OpenAI Decisions API) |
| embeddings | Voyage | `voyage-4` (1024 d) | `PL_VOYAGE_API_KEY` (verified); the default embedding space is Voyage `voyage-4`. OpenAI `text-embedding-3-small` (1536 d) is the switchable alternative and the fallback only while `PL_VOYAGE_API_KEY` is absent |
| OpenAI alternatives | OpenAI | `gpt-5.5` (generation), `gpt-6-luna` via the OpenAI **Decisions API** (classification decisions), `text-embedding-3-small` / `-large` | `PL_OPENAI_API_KEY` (verified, incl. a live `/v1/decisions` call) |

Important vendor facts that shape the design:

- Current Anthropic models (Opus 5.5, Sonnet 5.5, Haiku 5.5) **reject `temperature`/`top_p`/`top_k`**; they use
  adaptive thinking controlled by `effort` (`low`…`max`). Many current OpenAI reasoning models also ignore or reject
  temperature. Therefore temperature is a *capability-gated* setting (§8.7).
- Anthropic forbids forced `tool_choice` on current models — structured results use structured outputs
  (`output_config.format`), not forced tool calls.
- Spring AI 2.1 does **not** wrap the Anthropic Message Batches API or the OpenAI Batch API; the batch path calls the
  official SDK clients (`anthropic-java`, `openai-java`) that Spring AI already brings in.
- Spring AI 2.1.0 **does** ship a portable **Decision Model API** (`spring-ai-model`, package
  `org.springframework.ai.decision`: `DecisionModel.call(DecisionPrompt) → DecisionResponse`, sealed questions
  `YesNoQuestion | ChoiceQuestion | ScoreQuestion`, sealed answers `YesNoAnswer(probability) | ChoiceAnswer(value,
  confidence, probabilities) | ScoreAnswer(value, nearestLevel, confidence, probabilities) | RefusalAnswer`,
  `DecisionResponseMetadata(id, model, usage)`), with two implementations relevant here, both verified in the 2.1.0
  jars on Maven Central (2026-11-28):
  - `spring-ai-systemone` → `SystemOneDecisionModel` / `SystemOneClient` for TypeSafe's System One protocol (Jev).
    `YesNoQuestion` → `noul` (whenYes/whenNo → `criteria.true/false`), `ChoiceQuestion` → `choice`, `ScoreQuestion` →
    `score`. Built-in `RetryTemplate` (connection errors, timeouts, 429 honouring `retry-after`, 5xx); image input is
    not supported by this implementation.
  - `spring-ai-openai` → `OpenAiDecisionModel` for the **OpenAI Decisions API** (`POST /v1/decisions`, GA; guide
    `https://developers.openai.com/api/docs/guides/decisions`). The only supported model is **`gpt-6-luna`**. Question
    types `predicate` (→ probability), `choice` (2–255 values → choice, confidence, probabilities), `score` (2–10
    ordered levels → fractional score, confidence, probabilities); a per-question `refusal` answer can occur. 1–400
    questions per request against a shared `input` (text, message array, `input_json`, images). Usage: `input_tokens`
    (incl. cached), output tokens not charged; ≈ $0.10 per million input tokens; prompt caching on by default for
    shared input ≥ 1,024 tokens. **Not available through the OpenAI Batch API** (its `endpoint` enum does not list
    `/v1/decisions`). `openai-java` 4.101.0 also exposes it (`com.openai.models.decisions.DecisionCreateParams`) —
    the fallback if the Spring AI implementation has a blocker. A live call with `PL_OPENAI_API_KEY` returned 200
    (2026-11-28).
  The two are therefore **peers behind one Spring AI SPI**, exactly as `AnthropicChatModel` and `OpenAiChatModel` are
  for generation. The Decision API is new in 2.1.0 (released 2026-11-19); Step 03b confirms it against the vendors'
  documented wire format with contract tests (§12).
- Spring AI has no Voyage module; Voyage is a small `RestClient`-based `EmbeddingModel` implementation.
- **Jev is not a chat model.** TypeSafe AI's "System One" API (`POST https://api.typesafe.ai/v1/systemone`, bearer key,
  docs at `https://docs.typesafe.ai`, OpenAPI at `https://api.typesafe.ai/openapi.json`) takes a `model`, a `state`
  (string/object/array) and several independent named `questions` against that state. Question types: `noul` (yes/no →
  probability of true; optional `criteria {true, false}`), `choice` (1–255 named options in `criteria` → `choice`,
  `confidence`, `probabilities`), `score` (ordered rubric of 1–10 levels in `criteria` → probability-weighted fractional
  `score`, `confidence`, `probabilities`, `legend`), `box` (image localisation; not used). The response carries
  `answers`, the versioned `model` that answered and `usage {input_tokens (billed), output_tokens (free)}`. There is no
  free-text output, no JSON-schema mode, no batch API and no TypeSafe Java SDK; Spring AI 2.1.0 integrates it as a
  decision model (Decision Model API bullet above). Limits: 64k tokens per request (state + all questions), 32k per question (state + one question), body
  ≤ 32 MiB; `429`/`529` → retry with backoff (honour `retry-after`); `400 max_tokens_exceeded` when over context;
  `422` with a field path for malformed questions. Models: `jev-1.14.0`, `jev-1.13.0`, aliases `jev-latest`,
  `jev-preview` (both → `jev-1.14.0` today). Price ≈ $0.042 per million input tokens, i.e. negligible next to
  generation.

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
 model ── Vendor registry, PromptRepository, GenerationGateway, ClassificationGateway, EmbeddingGateway,
          LlmCall log (all model calls), ModelBatch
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

**Tag** (organization) — flat label with optional description; `origin USER | MODEL` (who created the label);
`BookTag(source = USER | MODEL, confidence, rejectedByUser)` so user tags live alongside model tags (R3.3). The tag
vocabulary is open: the model may introduce new labels, but only through the propose → canonicalise → decide flow of
§8.5 (a generation model proposes, a decision model maps proposals onto existing tags and decides applicability), so
the vocabulary does not fill with near-duplicates.

**Category** (organization) — subject taxonomy, two levels (category → subcategory) enforced by the aggregate;
`BookCategory(source = USER | MODEL, confidence)`. Model classification assigns into **existing** categories (a
decision among named options); when no existing category fits, the generation model's proposal is stored as a
`CategorySuggestion(bookId, proposedPath, status OPEN|ACCEPTED|DISMISSED)` for the owner, never auto-created (R6.6).

**Collection** (organization) — `MANUAL` (ordered set of BookIds; a book can be in many collections, R6.7) or `SMART`
(holds a `CatalogCriteria` value object; membership is evaluated at read time, so it always follows the matching books,
R6.8). `CatalogCriteria` is the same value object the catalog search API accepts — one concept, two uses.

**PdfBlob** (storage) — PostgreSQL large object OID + size + SHA-256. Deleting the row unlinks the LO (`lo` extension
`lo_manage` trigger).

**BookText** (processing) — `BookPage(pageNo, printedLabel, labelSource, text, charStart, charEnd)`. Character offsets
are global within the book's extracted text, so a passage is `(bookId, charStart, charEnd)` and can be mapped to pages.
`labelSource ∈ {PDF_PAGE_LABELS, HEADER_FOOTER, TOC_OFFSET, NONE}`.

**SectionTree** (processing) — `Section(parent, ordinal, level, kind FRONT_MATTER|CONTENTS|PART|CHAPTER|SECTION|APPENDIX|BIBLIOGRAPHY|INDEX|GLOSSARY|BACK_MATTER|PUBLISHER_MATTER,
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

`Intent` (on USER messages): `ANSWER, EXPLAIN, SUMMARIZE, TRANSLATE_EXPLAIN, APPLY, RESEARCH, COMPARE` (R8.1–R8.3),
with `intentSource USER | ROUTED`: the composer defaults to "Auto", in which case a choice decision picks the intent
(§8.5) and the message records that it was routed; an explicit user choice is never overridden.

**DiscoveryRun** (discovery) — persisted input + result of a discovery query (subject → books, prerequisites, next
reads, alternatives, conflicts), with citations of the same shape as conversation citations.

**LlmCall / PromptRevision / ModelBatch** (model) — audit trail (§8.6).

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
| `model` | vendor registry, `GenerationGateway`, `ClassificationGateway` (typed decisions), `EmbeddingGateway`, `BatchGateway`, `PromptRepository` (generation prompts and decision files), `LlmCallLog`, model catalog/capabilities, stub vendor | shared |
| `catalog` | Book & Author aggregates, upload + eligibility, catalog-ready processing (cover, identification), catalog search, `BookCard` read model, file download | storage, model |
| `organization` | tags, categories, reading state, collections, smart collections | catalog (ids, criteria) |
| `processing` | stage pipeline/jobs, text extraction, page labels, TOC detection/parsing, section tree, chunking, embeddings & spaces, highlight geometry | storage, model, catalog (events) |
| `knowledge` | `CLASSIFY` stage (book tags/categories written through the organization API), summaries, concept graph, references, overlap | processing, model, organization |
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
  EXTRACT_TEXT      local   per-page text with deterministic PDFBox settings; NO_TEXT_LAYER detection (rule, no model)
  PAGE_LABELS       local   printed labels: PDF /PageLabels → header/footer number detection → none
  TOC_LOCATE        local+D user page range wins; else outline; else score TOC pages in first 40 / last 40 pages;
                            ambiguous candidates only → yes/no decision "is this a contents page?"
  TOC_PARSE         gen*    parse TOC page text → entries (title, level, printed page)   [skipped if outline used]
  SECTION_MAP       local+D printed page → PDF page via labels (or offset fit); refine by heading search;
                            build SectionTree; fallback: font-size heading detection, then synthetic sections;
                            section kind = one choice decision per entry (one request per book)
  CHUNK             local   section-bounded chunks (~700 tokens, 15 % overlap within a section)
  EMBED             emb*    embeddings in ACTIVE space  ──────────────────────────► chatReadyAt
  CLASSIFY          gen*+D  tag proposals (generation) → canonicalise + applicability + category (decisions)
  SUMMARIZE         gen*    section summaries (leaf → chapter → book)
  EXTRACT_KNOWLEDGE gen*    concepts, mentions+statements, relations, work references per section
  LINK_KNOWLEDGE    D       canonicalise concepts across library, resolve references to owned books (choice decisions)
  OVERLAP           local+D chunk-ANN against other books → book & section overlap; top section pairs confirmed by a
                            rubric-score decision ──────────────────────────────────────► discoveryReadyAt
gen* = generation calls: BatchGateway in BATCH mode, GenerationGateway in SYNC mode.
emb* = embeddings: vendor batch where supported, else online in the background.
D    = classification decisions (ClassificationGateway): always online, in both modes — neither TypeSafe nor the
       OpenAI Decisions API has a batch interface (§8.5).
```

CLASSIFY, SUMMARIZE and EXTRACT_KNOWLEDGE only need EMBED/CHUNK output, not each other; the DAG lets them run in
any order after EMBED, and LINK_KNOWLEDGE/OVERLAP after EXTRACT_KNOWLEDGE.

Interpretation (to confirm, §13): "synchronous" catalog processing = the upload request returns only after the book is
catalog-ready. "Synchronous" indexing = immediately executed with online API calls by background workers (the request
does not block for minutes); "batch" = submitted to vendor batch APIs (lower cost, completion up to 24 h).

### 5.2 Job engine

- Table `processing_job` with `FOR UPDATE SKIP LOCKED` polling by a small worker pool (`@Scheduled` + virtual threads).
  Stage DAG is code: each stage is a Spring bean implementing `Stage { key(), after(): Set<StageKey>, prepare(),
  runOnline(), toBatchRequests(), applyBatchResults() }` and declares its predecessors itself (no central list — new
  stages are added without editing a shared file); the engine validates the DAG at startup. One stage definition
  serves both modes. Classification decisions inside a stage are made online in `runOnline` or `applyBatchResults`
  (e.g. CLASSIFY in BATCH mode: tag proposals go into the vendor batch; when results arrive, `applyBatchResults` runs
  the decisions online and writes the assignments).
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
  the model is not asked to find it (R3.2). When the scorer is not decisive (top score below a threshold, or two runs
  within a margin), the ambiguous candidate pages (≤ 6) are sent to the decision `processing/toc-page` — one request,
  state = the candidate pages' text, yes/no questions `isContents` and `continuesContents` per page. The local score
  stays the primary signal; the decision only breaks ties.
- **Section kind** (`FRONT_MATTER|CONTENTS|PART|CHAPTER|SECTION|APPENDIX|BIBLIOGRAPHY|INDEX|GLOSSARY|BACK_MATTER|PUBLISHER_MATTER`) is a classification, not extraction:
  `TOC_PARSE` extracts title, level and printed page only; `SECTION_MAP` then asks the decision `processing/section-kind`
  — one request per book, state = the whole entry list with levels, one choice question per entry. This also labels
  trees that came from the outline or heading detection, where no generation call happened.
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
  - query rewriting for follow-ups: a yes/no decision `answer/needs-context` ("does this question depend on the
    conversation to be understood?") gates the generation call `answer/condense-query`, which runs only when needed;
    both logged.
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
2. Intent: the user's explicit intent, or — composer "Auto" — the choice decision `answer/route-intent` (options = the
   intents available; below its acceptance threshold the intent falls back to `ANSWER`); `intentSource` recorded.
3. Resolve scope; rewrite query if follow-up (§6); retrieve passages (intent-specific: SUMMARIZE uses section summaries
   + their supporting chunks; COMPARE retrieves per book with quotas; RESEARCH runs a tool loop).
4. Passage relevance filter (configurable; default on in `STRICT_LIBRARY`, off otherwise): decision
   `answer/passage-relevance` — state = the question, one yes/no question per passage ("does this passage bear on the
   question?"); passages below threshold are dropped before generation (never below a minimum of 3 kept).
5. Choose prompt `answer/<intent>.md` and grounding block `answer/grounding-<mode>.md`; render with passages labelled
   `[P1]…[Pn]` (each passage header gives book, author, chapter/section path, printed page, PDF page).
6. Stream via `GenerationGateway.stream` → SSE to UI: events `passages`, `delta`, `citation`, `done`, `error`.
7. On completion: parse markers, strict-mode support check (§7.2), create `Citation`s, compute highlights, persist.

### 7.2 Output contract (vendor-neutral)

- The model writes Markdown with inline markers `[P3]` (one or more per claim). In `LIBRARY_FIRST` and `GENERAL`
  modes, sentences from general knowledge are wrapped `<gk>…</gk>`; the UI renders them with a "General knowledge" label
  (R7.9, R7.10).
- `STRICT_LIBRARY`: the grounding prompt requires every substantive sentence to cite; if the scope does not answer, the
  model states what the sources establish and where their evidence ends (R7.8). The post-check is a classification:
  decision `answer/claim-support` — state = the labelled passages, and per answer sentence two yes/no questions:
  `substantive` ("does the sentence make a claim about the subject matter?") and `supported` ("is the sentence
  supported by the passages it cites, [P3]…?"). A substantive sentence that is uncited or not supported above
  threshold is flagged; if any are flagged, a single repair pass (generation) is requested with the flagged sentences
  (logged with `parent_call_id`). Flags that survive the repair are stored on the message and shown as "unsupported"
  in the UI rather than silently kept.
- Vendor-native citation features (Anthropic citations) are deliberately not used: they are incompatible with
  structured outputs and not portable to OpenAI; the marker contract works for every vendor and for the stub.
- COMPARE uses structured output (JSON schema): per author/book → definitions, assumptions, limitations, positions,
  each item with passage labels; plus `disagreements[]` with sides. Each proposed disagreement is then verified by the
  decision `knowledge/position-stance` (choice `conflicting | alternative | agreeing | unrelated` over the two sides'
  statements and passages); only `conflicting` above threshold stays in the disagreement table, the rest are kept in
  `message.structured.rejectedDisagreements` for inspection. Rendered as per-author columns and a disagreement table;
  each author's evidence panel lists only that author's citations (R8.3, R10.7).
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

`Vendor` = `(key, credentials, baseUrl, roles, available)`. The model layer has three **roles**, each with its own port:
generation (`GenerationGateway`, free text / structured output / tools), classification (`ClassificationGateway`,
typed decisions) and embeddings (`EmbeddingGateway`). A vendor serves the roles it has an adapter for. Built-ins:

| Key | Generation | Classification (decisions) | Embeddings | Batch | Implementation |
|---|---|---|---|---|---|
| `anthropic` | yes | — | — | Message Batches (generation) | Spring AI `AnthropicChatModel` built programmatically; batch via `anthropic-java` |
| `openai` | yes | yes — Decisions API, `gpt-6-luna` | yes | Batch API for generation + embeddings; **not** for decisions | Spring AI `OpenAiChatModel`, `OpenAiDecisionModel`, `OpenAiEmbeddingModel`; batch via `openai-java` |
| `typesafe` | — | yes — System One, `jev-1.14.0` | — | none (decisions run online) | Spring AI `SystemOneDecisionModel` over `SystemOneClient` (base URL `https://api.typesafe.ai`, bearer `PL_TYPESAFE_API_KEY`) |
| `voyage` | — | — | yes | none assumed (EMBED runs online) | custom `EmbeddingModel` over `RestClient` (`POST /v1/embeddings`) |
| `stub` | yes | yes | yes | yes for generation (simulated latency) | deterministic, offline (§8.8); used by all automated tests and the automated e2e |

The requirements' "Jev" is TypeSafe AI's model; the vendor key is the company (`typesafe`) and the model id is the
model (`jev-1.14.0`), the same split as `anthropic` / `claude-…`. The two decision adapters are **peers** behind
Spring AI's `DecisionModel` SPI, and our `ClassificationGateway` sits above that SPI exactly as `GenerationGateway`
sits above `ChatModel`: module code never sees Spring AI types.

Model clients are built by the `VendorRegistry` only when credentials are present; Spring AI model auto-configuration
is disabled (`spring.ai.model.chat=none`, `spring.ai.model.embedding=none`, `spring.ai.model.decision=none`, …) so
missing keys never break startup and no network call happens at startup. `/api/models` reports availability per vendor
and role. The TypeSafe base URL is a property (`personal-library.vendors.typesafe.base-url`, default
`https://api.typesafe.ai`) — not a documented environment variable; tests point it at a local mock server.

### 8.2 Prompts as files

- Location: `src/main/resources/prompts/**.md` (the "application resources directory"). At runtime the service reads
  from `PL_PROMPTS_DIR` (compose bind-mounts the repo's `src/main/resources/prompts` there); the classpath copy is the
  fallback. Each use checks the file's mtime/hash (cheap), so edits take effect on the next call without restart or
  recompilation (R12.5).
- Two kinds of prompt file share location, frontmatter core (`id, version, role, vendor, model, variables`), hot
  reload and revision tracking: **generation prompts** (`role: generation`, below) and **decision files**
  (`role: classification`, §8.5.2). Each gateway accepts only its own role.
- Generation prompt format:

```markdown
---
id: answer/compare            # defaults to path
version: 3                    # human-managed; logged
role: generation              # generation | classification (decision file, §8.5.2)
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
2. Role switch: `personal-library.models.roles.<role>.vendor` / `.model` when set (e.g.
   `roles.classification: {vendor: openai, model: gpt-6-luna}`) — the deliberate, configuration-only "switch to OpenAI
   for generation / classification decisions" of R12.2. It applies to every prompt file of that role without editing
   them; the files still record what was requested. From step 21 the Settings UI can set it at runtime
   (`user_settings.model_roles`, overriding the configured default).
3. Prompt frontmatter `vendor`/`model`.
4. Only if that vendor has **no credentials** (key absent): `personal-library.models.substitutions.<vendor>` (defaults
   `typesafe → openai/gpt-6-luna`, `anthropic → openai/gpt-5.5`). The substitute must serve the same role. A vendor
   whose key is present but rejected (401) is **not** substituted — the call fails visibly, so a broken key is noticed
   instead of silently costing a different vendor. Substitution is logged on every call (`vendor_requested` vs
   `vendor`), shown in the UI, and can be disabled (`strict-vendors: true` makes the call fail instead).

Embeddings have no prompts: `personal-library.embeddings.spaces` defines spaces; `active-space` selects one; the
requested default (`voyage/voyage-4`) is used when available, otherwise the configured fallback space
(`openai/text-embedding-3-small`).

### 8.4 Gateway API (module `model`)

```
GenerationGateway.complete(PromptCall) -> GenerationResult   // text or structured
GenerationGateway.stream(PromptCall, sink) -> GenerationResult
GenerationGateway.withTools(PromptCall, tools, maxRounds) -> GenerationResult
ClassificationGateway.decide(DecisionCall) -> DecisionOutcome // typed answers, §8.5
BatchGateway.submit(List<PromptCall>) -> BatchHandle ; poll(handle) ; results(handle)   // generation only
EmbeddingGateway.embed(space, texts, purpose) -> vectors ; submitBatch(...) where supported
PromptCall   = prompt id + variables + overrides + context (traceId, purpose, bookId?, messageId?)
DecisionCall = decision id + variables + overrides + context (same shape)
```

All calls (online, streamed, batched, decisions, embeddings) are logged by the gateway itself, not by callers.

### 8.5 Classification decisions

Classification is a capability of its own, not "a chat model that returns JSON". A decision asks typed questions
about one piece of state and gets typed, probability-bearing answers; the caller applies a threshold from the decision
file. This matches what both requested classification vendors actually are (TypeSafe System One, OpenAI Decisions API)
and it makes every classification in the app auditable as "question → probabilities → accepted or not".

#### 8.5.1 Port and typed results (module `model` API)

```
ClassificationGateway.decide(DecisionCall) -> DecisionOutcome
DecisionOutcome
  .yesNo(question[, itemKey])  -> YesNo(probability, accepted)                      | Refused
  .choice(question[, itemKey]) -> Choice(option, confidence, probabilities: Map<option, p>,
                                         accepted, abstained)                       | Refused
  .score(question[, itemKey])  -> Score(value /*fractional*/, nearestLevel, levelLabel, confidence,
                                        probabilities: List<p>, accepted)            | Refused
  .model()  // versioned id that answered, e.g. jev-1.14.0
```

- `accepted` is computed by the gateway from the decision file: yes/no → `probability ≥ accept-at`; choice →
  `confidence ≥ accept-at` and the option is not the declared `abstain` option (`abstained` then true); score →
  `confidence ≥ accept-at` and `nearestLevel ≥ min-level` when declared. Callers branch on `accepted`, never on raw
  numbers, so thresholds stay editable configuration.
- `Refused` (OpenAI returns a per-question refusal; TypeSafe does not) is treated as not accepted and logged.
- `itemKey` addresses questions expanded from a list (`for-each`, §8.5.2); the gateway maps generated question names
  (`applies_17`) back to domain keys (a tag id), so domain code never handles vendor names.
- Portable constraints (the intersection of both vendors, validated at load): choice 2–255 options, score 2–10 levels,
  text state only (no images; `box` is not part of the port — no use case, and the Spring AI System One
  implementation rejects images).
- Implementation: `SpringAiClassificationGateway` renders the decision file, maps questions to Spring AI
  `YesNoQuestion` / `ChoiceQuestion` / `ScoreQuestion`, calls the resolved vendor's `DecisionModel`, maps answers back
  and logs. Vendor adapters are therefore configuration of Spring AI models, not our own HTTP code:
  - **TypeSafe** — `SystemOneDecisionModel` over `SystemOneClient` (bearer `PL_TYPESAFE_API_KEY`). Two clients with
    different `RetryTemplate`s: *background* (indexing: up to 6 retries, 1 s → 60 s backoff, honour `retry-after`,
    total ≤ 5 min) and *interactive* (query time: 2 retries, total ≤ 10 s).
  - **OpenAI** — `OpenAiDecisionModel` (`gpt-6-luna`, `PL_OPENAI_API_KEY`), same two retry profiles via the client's
    `max-retries`/timeout.
  - **Stub** — `StubDecisionModel implements DecisionModel` (§8.8).
- Request sizing: the gateway estimates tokens (conservative chars/3) and splits `for-each` questions across several
  requests with the same state so each request stays within the vendor's limits (TypeSafe 64k per request / 32k per
  question; OpenAI ≤ 400 questions per request). Questions are independent, so splitting does not change answers; the
  repeated state is cheap (TypeSafe bills ≈ $0.042/M input tokens; OpenAI caches a shared prefix ≥ 1,024 tokens). A
  `400 max_tokens_exceeded` halves the question set and retries; a single question that still does not fit fails
  with `DECISION_TOO_LARGE` — state assemblers budget their state (≤ 24k estimated tokens) so this signals a bug. The
  TypeSafe long-context header is not used (slower, less accurate, and not exposed by the Spring AI options).
- Errors: 429/529/5xx/timeouts → retry per profile; 401 → `VENDOR_AUTH_FAILED` (no substitution, §8.3); 422 →
  `DECISION_REQUEST_INVALID` with the field path (a mapping bug, caught by contract tests); a per-vendor concurrency
  limiter (`personal-library.vendors.<v>.max-concurrency`, default 4) keeps background workers under rate limits.
- **Batch indexing path:** neither vendor offers batch for decisions (TypeSafe has no batch API; the OpenAI Batch API
  does not accept `/v1/decisions`). Decisions therefore always run online, inside `runOnline` or `applyBatchResults`
  of the stage that needs them, also when the book is indexed in BATCH mode. This loses nothing worth having: decisions
  cost ~1 % of generation per book and return in well under a second; the BATCH mode's purpose — cheaper generation —
  is unaffected. `BatchGateway` accepts generation calls only.

#### 8.5.2 Decision files (classification "prompts")

The requirement that every model prompt is an editable Markdown file with YAML frontmatter (version, model, vendor),
hot-reloaded and revision-tracked, applies unchanged. A decision file's frontmatter declares the question structure;
its body holds the state template and each question's instructions (Mustache, like generation prompts). The same file
drives every classification vendor — the adapter maps the portable question types, and nothing vendor-specific
appears in the file except the requested vendor/model and optional per-vendor thresholds.

```markdown
---
id: organization/book-tags
version: 1
role: classification
vendor: typesafe                 # requested vendor (R12.4)
model: jev-1.14.0                # requested model; pinned (thresholds are tuned per model version)
variables: [book, candidates]
questions:
  applies:
    type: yes-no                 # yes-no | choice | score
    for-each: candidates         # one question per list item; the item is {{item.*}}, its key is item.key
    criteria:                    # optional for yes-no; TypeSafe criteria.true/false, OpenAI instruction lines
      yes: The book treats this subject substantially (a chapter or a recurring theme).
      no: The subject is absent or only mentioned in passing.
    accept-at: 0.70
    accept-at-by-vendor: { openai: 0.75 }   # optional; different models are calibrated differently
---
## State
Title: {{book.title}} — {{book.authors}}
{{book.description}}
Contents: {{book.tocOutline}}

## Question applies
Does this book cover the subject "{{item.name}}"? {{item.description}}
```

Choice and score questions:

```yaml
  kind:                                   # processing/section-kind
    type: choice
    for-each: entries
    options:                              # static options: name → description
      CHAPTER: A numbered or titled chapter of the main text
      FRONT_MATTER: Preface, foreword, acknowledgements, contents, introduction before chapter 1
      BACK_MATTER: Index, bibliography, glossary, notes, about the author
      # …
    accept-at: 0.6
  same-as:                                # organization/tag-canonical
    type: choice
    for-each: proposals
    options-from: item.candidates         # dynamic options from data, rendered per item
    option-name: "{{key}}"
    option-description: "{{name}} — {{description}}"
    options: { NEW: "None of the listed tags means the same thing" }   # static options appended
    abstain: NEW
    accept-at: 0.6
  overlap:                                # knowledge/section-overlap
    type: score
    levels:                               # ordered lowest → highest; label + description
      - { label: unrelated, description: Different subjects }
      - { label: same-topic, description: Same subject, different content and arguments }
      - { label: overlapping, description: Substantially the same arguments or examples }
      - { label: near-duplicate, description: Largely the same text or a close paraphrase }
    min-level: 2
    accept-at: 0.5
```

- Body sections: `## State` (required, rendered once per request) and `## Question <name>` (required per question;
  rendered per item for `for-each`). The rendered state is sent as TypeSafe `state` / OpenAI `input` (text); the
  rendered instructions as each question's instructions.
- Validation at load (invalid edit keeps the last valid revision, as for generation prompts): known types; every
  question has its body section; static option counts and level counts within the portable limits; `abstain` names an
  option; thresholds in 0…1; `vendor` serves the classification role; declared variables match usage. Dynamic option
  lists are checked at call time (more than 255 → `DECISION_TOO_MANY_OPTIONS`; callers shortlist first).
- Versioning and audit: identical to generation prompts — every distinct content hash becomes a `prompt_revision`;
  each `llm_call` row of a decision references the revision, `prompt_id` and `prompt_version`; thresholds are part of
  the file, so a changed threshold is a new revision and traceable.

#### 8.5.3 What is classification and what is not

Classification = a choice among options the application supplies, a yes/no judgement, or a rubric level. Anything that
must produce new text or extract free-form values stays generation (Anthropic by default).

| Decision file | Type | State → questions | Used by (step) | Below threshold |
|---|---|---|---|---|
| `system/ping-decision` | yes-no + choice + score | fixed sample text | Settings "Test model" (03b) | — |
| `processing/toc-page` | yes-no ×2 per page | ambiguous candidate pages → `isContents`, `continuesContents` | `TOC_LOCATE` (07) | local scorer's best run |
| `processing/section-kind` | choice per entry | the entry list → kind of each entry (6 kinds) | `SECTION_MAP` (07) | keyword/level heuristic, else `SECTION` |
| `organization/tag-canonical` | choice per proposal | book profile → proposal ↔ ≤ 20 trigram-nearest existing tags + `NEW` | `CLASSIFY` (10b) | treated as `NEW` |
| `organization/book-tags` | yes-no per candidate | book profile → applies(tag) for the existing vocabulary + new proposals | `CLASSIFY` (10b) | not assigned |
| `organization/book-category` | choice, then choice | book profile → top-level category + `NONE`; then subcategory of the chosen one + `NONE` | `CLASSIFY` (10b) | `CategorySuggestion` from the proposal |
| `answer/passage-relevance` | yes-no per passage | question → relevant(passage) | answers, strict default (13) | passage dropped (≥ 3 kept) |
| `answer/claim-support` | yes-no ×2 per sentence | labelled passages → `substantive`, `supported` | strict-mode check (13) | flagged → repair pass |
| `answer/needs-context` | yes-no | last exchanges + question → depends on context? | follow-ups (15) | condense (safe default) |
| `answer/route-intent` | choice | question (+ scope summary) → intent | composer "Auto" (16; COMPARE option from 17) | `ANSWER` |
| `knowledge/position-stance` | choice per pair | topic → pair of authors' statements → `conflicting / alternative / agreeing / unrelated` | compare verification (17), conflicts & alternatives (20) | pair excluded |
| `knowledge/merge-concepts` | choice per new concept | section context → ≤ 20 embedding-nearest existing concepts + `NEW` | `LINK_KNOWLEDGE` (18) | `NEW` concept |
| `knowledge/resolve-reference` | choice per reference | reference text → fuzzy-matched owned books + `NONE` | `LINK_KNOWLEDGE` (18) | unresolved |
| `knowledge/section-overlap` | score + choice | two sections' representative chunks → overlap level; topic = one of their shared concepts + `OTHER` | `OVERLAP` (18) | pair not stored; topic falls back to headings |

Stays **generation**: book identification (free text title/author/…, cover-image input for scanned books), TOC parsing
(extraction of titles and printed pages), **tag proposals** (`organization/propose-tags`: up to 8 new labels with
descriptions and, if needed, a proposed category path — the open-vocabulary part), summaries, knowledge extraction
(concepts, author statements, relations, references — mention kind and relation type are emitted by the same
extraction pass; a second decision pass over every section would double the reading cost for little gain), query
condensation, conversation titles, every answer, the compare JSON, discovery syntheses and reasons.

Stays **deterministic** (no model): scanned-vs-text (`NO_TEXT_LAYER`, a character-count rule — exact and free),
printed page labels, the primary TOC page score, chunking, chunk-ANN overlap candidates, the "≥ 2 books" rule for
COMPARE, related-books reasons assembled from stored relations.

**Open vocabulary (model-identified tags, R3.3).** A decision model only chooses among supplied options, so new labels
come from generation and are then disciplined by decisions: (1) `propose-tags` (generation) suggests labels;
(2) `tag-canonical` maps each proposal onto an existing tag or `NEW` (prevents "DDD" / "Domain-Driven Design" twins);
(3) `book-tags` decides applicability for the whole existing vocabulary plus the surviving new labels — the
vocabulary is sent in full, split across requests if large, so the decision is not limited to what the generator
happened to propose; (4) assignments above threshold are stored as `BookTag(source=MODEL, confidence)`; new labels are
created with `origin MODEL`. Tags the user removed are remembered (`rejectedByUser`) and never re-added. With an empty
vocabulary (first books) step (3) sees only proposals.

### 8.6 LLM call log

Table `llm_call` (covers every model call — generation, decisions, embeddings): id, trace_id, parent_call_id, purpose,
role, prompt_revision_id, prompt_id, prompt_version, vendor_requested, model_requested, vendor, model (the versioned id
the vendor reports, e.g. `jev-latest` requested → `jev-1.14.0`), mode (`ONLINE|STREAM|BATCH|DECISION|EMBEDDING`),
parameters (jsonb, incl. ignored/unsupported ones; for decisions the thresholds applied and `split k/n`), request
(jsonb, vendor-neutral: messages, or for decisions the rendered state and questions), response (jsonb, the vendor
response as returned by the client), result (jsonb, vendor-neutral typed result: per question type, probabilities,
confidence, accepted), response_text, status, error, input/output/cache-read/cache-write/reasoning tokens, latency_ms,
model_batch_id, batch_custom_id, book_id, conversation_id, message_id, started_at, finished_at (R12.6). One row per
vendor request (a split decision yields several rows with the same trace and `parent_call_id` = the first). Embedding
calls store input count and token usage, not the vectors. `trace_id` ties together all calls of one upload/indexing
run/question. UI: filterable list and a detail view with prompt revision diff against the current file (R12.7); a
decision row shows its questions with probabilities and accepted/rejected badges.

### 8.7 Effort and temperature

`ModelCatalog` (config) lists selectable models with capabilities: `supportsEffort`, effort levels, `supportsTemperature`,
context window, `structuredOutput`, `tools`, `decisions` (question types, max questions/options/levels per
request, per-request/per-question token limits). Decision models have no effort or temperature. Effort maps to Anthropic `output_config.effort` and OpenAI
`reasoning_effort`. Temperature is sent only when supported; the UI disables the slider with an explanation otherwise,
and the log records the selected-but-unsupported value under `parameters.ignored` (R7.11).

### 8.8 Stub vendor

Deterministic, so tests assert real behaviour:
- Embeddings: hashed bag-of-words (+ bigrams) into a fixed-dimension unit vector — similar texts are close.
- Decisions: `StubDecisionModel` (a Spring AI `DecisionModel`, so the real gateway, mapping, thresholds, splitting and
  logging are exercised). Generic behaviour: lexical overlap between the state and each option's name + description
  (choice), between the state and the question instructions/criteria (yes-no), and between the state and each level
  description (score), turned into probabilities by a fixed softmax. Per-decision `StubDecider` beans (keyed by
  decision id, discovered by component scan) override it where tests need scripted outcomes (e.g. `claim-support`
  flags sentences containing `UNSUPPORTED`).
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

Extensions: `vector`, `lo`, `pg_trgm`, `unaccent`. All IDs `uuid` (UUIDv7). Timestamps `timestamptz`. Flyway files
from Step 03 on are named `V<step code>_<seq>__…` (reserved range per step, out-of-order disabled — see `steps.md`
"Parallel execution").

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
              tag(id, name, normalized_name unique, description, origin)  -- GIN trgm(normalized_name)
              book_tag(book_id, tag_id, source, confidence, rejected_by_user, llm_call_id)
              category(id, parent_id null, name, ordinal; unique(parent_id, name); depth ≤ 2 by trigger/check)
              book_category(book_id, category_id, source, confidence, llm_call_id)
              category_suggestion(id, book_id, proposed_path text[], status, llm_call_id, created_at)
              collection(id, name unique, kind, description, criteria jsonb null, created_at)
              collection_book(collection_id, book_id, position, added_at)
              user_settings(id = 1, language, default_model_selection jsonb, default_retrieval jsonb,
                            model_roles jsonb)   -- runtime role switch (§8.3), step 21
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
              message(id, conversation_id, parent_id, role, intent, intent_source, content, structured jsonb,
                      unsupported_claims jsonb, settings_snapshot jsonb, status, trace_id, created_at)
              message_passage(message_id, label, chunk_id, rank, score)
              citation(id, message_id null, discovery_run_id null, ordinal, label, chunk_id null (set null on delete),
                       book_id, section_id null, title, authors, edition, chapter_title, section_title,
                       printed_page_label, pdf_page, pdf_page_end, char_start, char_end, excerpt, gaps text[],
                       highlight jsonb)
discovery     discovery_run(id, kind, input jsonb, result jsonb, trace_id, created_at)
model         prompt_revision(id, prompt_id, version, sha256, frontmatter jsonb, body, first_seen_at; unique(prompt_id, sha256))
              llm_call(... §8.6 ...)  -- btree(trace_id), (book_id), (message_id), (started_at desc)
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
- Env (`.env.example`): `PL_ANTHROPIC_API_KEY`, `PL_OPENAI_API_KEY`, `PL_VOYAGE_API_KEY`, `PL_TYPESAFE_API_KEY`,
  `PL_MODEL_PROFILE` (`default` | `stub`), `PL_DATA_DIR`, `PL_HTTP_PORT`, `POSTGRES_PASSWORD`. There is no base-URL
  variable for TypeSafe (property `personal-library.vendors.typesafe.base-url`, §8.1). The former `PL_JEV_BASE_URL` /
  `PL_JEV_API_KEY` placeholders from Step 01 are removed in Step 03.
- Parallel e2e instances (see `steps.md` "Parallel execution"): `e2e.ps1 -Instance <name>` runs compose project
  `pl-e2e-<name>` with its own ports and data directory, so several worktrees can run e2e at once.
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
| Prompt contract | JUnit | every prompt file parses; variables match; schemas valid; every generation prompt has a stub responder; every decision file validates (types, limits, body sections) and renders against sample variables | `./gradlew test` |
| Decision wire contract | JUnit + a local mock HTTP server (base URLs pointed at it) | the real `SystemOneDecisionModel` / `OpenAiDecisionModel` driven through our gateway: request bodies compared with golden JSON built from the vendors' documented shapes (TypeSafe `noul/choice/score` + `criteria`; OpenAI `predicate/choice/score` + `choices/levels`) and validated against vendored OpenAPI snapshots (`src/test/resources/contracts/typesafe-openapi.json`, OpenAI decisions schema excerpt, each with retrieval date); documented response examples mapped to typed results; 429 `retry-after`, 529, 400 `max_tokens_exceeded` split, 401, 422 handling | `./gradlew test` |
| Live (opt-in) | JUnit tag `live`, `./gradlew liveTest` | one smoke per vendor role when keys exist (Anthropic, OpenAI chat + decisions, TypeSafe decisions, Voyage); never in default build | manual |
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
| D12 | Vendor substitution only when a vendor's key is absent (`typesafe → openai/gpt-6-luna`), plus an explicit per-role switch (`models.roles.<role>`) | fail when a vendor is missing; substitute also on auth errors | App stays runnable with any subset of keys; substitution is visible in logs/UI and can be switched off. A present-but-rejected key fails loudly instead of silently moving spend to another vendor |
| D17 | Classification is its own role with a typed decision port (`ClassificationGateway`: yes-no / choice / score with probabilities and thresholds) | classification as chat prompts returning JSON | Fits what both requested classification vendors are (TypeSafe System One, OpenAI Decisions API — no free text); calibrated probabilities instead of self-reported confidence; thresholds become editable data; ~1 % of generation cost. Cost: a second prompt format, and open-vocabulary tagging needs a generation step in front (D21) |
| D18 | Vendor adapters via Spring AI 2.1 `DecisionModel` (`SystemOneDecisionModel`, `OpenAiDecisionModel`) under our own port | own `RestClient` for `/v1/systemone` + `openai-java` `decisions()` | Peers behind one SPI, retries and mapping maintained upstream, matches how chat models are used. Cost: the Decision API is 9 days old; we pin behaviour with contract tests against the documented wire format and keep the own-client route as fallback |
| D19 | Decision files: frontmatter declares questions (type, criteria/options/levels, `for-each`, `options-from`, thresholds), body holds state + instruction templates | build questions in Java, keep only instruction text in files | All classification wording, options, rubrics and thresholds stay editable without recompiling (R12.3–R12.5) and are revisioned. Cost: a small templating DSL to validate |
| D20 | Decisions always online, also in BATCH indexing | force decisions into vendor batches | Neither vendor supports batch for decisions; they are cheap and fast. Cost: BATCH-mode books make some online calls while the generation batch is pending or applied |
| D21 | Open-vocabulary tags = propose (generation) → canonicalise + decide (classification) | tags only from a fixed vocabulary; tags fully by generation | Satisfies "tags the model identifies" without near-duplicate sprawl; applicability is judged against the whole vocabulary. Cost: two vendors per CLASSIFY run |
| D22 | Pin `jev-1.14.0` (not `jev-latest`) in decision files | alias `jev-latest` | Thresholds are tuned per model version (TypeSafe's own recommendation); aliases move silently. The log still records the answering version, so either choice is auditable. Cost: upgrades are a deliberate edit + re-validation |
| D13 | Concepts/positions extracted at index time; conflicts/alternatives synthesised on demand | precompute all pairwise conflicts | Precomputing pairwise conflicts is O(n²) model calls; extraction-time statements make on-demand synthesis cheap and well-cited |
| D14 | Smart collection = saved `CatalogCriteria`, evaluated at read time | materialised membership | Membership always follows matching books (R6.8); no sync bugs. Cost: evaluation per view (cheap at this scale) |
| D15 | Separate nginx UI container | serve UI from Spring Boot static resources | Clean front/back separation, matches repo layout, SSE proxying is explicit. Cost: one more container |
| D16 | Latest GA Boot 4.2.0 / Spring AI 2.1.0 (9 days old) | Boot 4.1.3 / Spring AI 2.0.3 | Aligned pair, longest support window; fallback documented in step 1 |

---

## 14. Open questions / assumptions (owner to confirm)

1. **"Jev" — answered (2026-11-28).** Jev is TypeSafe AI's decision model (System One API), key
   `PL_TYPESAFE_API_KEY`, verified live. It is a typed decision model, not a chat model; the design is §8.5. Remaining
   assumptions for the owner: (a) initial `accept-at` thresholds in the decision files are educated guesses until
   tuned on real books (the call log keeps every probability, so tuning is a file edit); (b) the composer defaults to
   intent "Auto" (routing by decision) with explicit intents always available; (c) the passage-relevance filter is on
   by default only in strict-library mode; (d) the OpenAI alternative for classification decisions is the OpenAI
   Decisions API with `gpt-6-luna`, its only supported model.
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
14. **Default models** (`claude-opus-5-5` answers, `claude-haiku-5-5` extraction, `jev-1.14.0` classification with
    `gpt-6-luna` as the OpenAI decision alternative/substitute) and their cost are acceptable; batch indexing
    recommended for the 40 GB backfill (generation only — decisions run online, §8.5).
15. **Network exposure**: the UI port is bound to `127.0.0.1` only (no auth by design).
