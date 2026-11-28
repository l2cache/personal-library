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

## Parallel execution

Steps may be developed concurrently by separate developers where the dependency graph and the code coupling allow it.
The numbering stays the merge order.

### Hard dependencies

Only real prerequisites (code or data the step cannot work without). "Merge after" marks steps that are logically
independent but edit the same core classes so heavily that running them concurrently would cost more in conflicts
than it saves.

| Step | Hard dependencies | Merge after (coupling only) |
|---|---|---|
| 01, 02 | done | |
| 03 Model layer I | 01 | |
| 03b Classification decisions | 03 | |
| 04 Catalog-ready processing | 02, 03 | |
| 05 Reader | 04 | |
| 06 Pipeline + local extraction | 04 | 05 (both touch `/api/books/{id}/pages`) |
| 07 TOC parsing + sections | 03b, 05, 06 | |
| 08 Chunking + embeddings | 07 | |
| 09 Batch path | 08 | |
| 10 Organisation + catalog search | 04 | |
| 10b Model tags + categories (CLASSIFY) | 03b, 07, 09, 10 | |
| 11 Collections | 10 | |
| 12 Scopes + passage search | 05, 08, 11 | |
| 13 Conversations + citations | 03b, 12 | |
| 14 Citation highlight | 13 | |
| 15 Conversation tree | 13 | |
| 16 Summaries + intents | 09, 13 | 15 (AnswerService, composer) |
| 17 Author comparison | 16 | 14 |
| 18 Knowledge graph + references | 03b, 09 | |
| 19 Discovery I | 13, 18 | |
| 20 Discovery II | 10, 17, 19 | |
| 21 Embedding-space + vendor switching | 03b, 09, 18 | |
| 22 Requirements e2e | all | |

Compared with the former chain: 10 no longer waits for 05–09 (organisation and search are model-free; the model part
moved to 10b), 18 no longer waits for 16 (knowledge extraction needs chunks and the batch path, not summaries), and
21 no longer waits for 20.

### Waves

A wave starts when the hard dependencies of its steps are merged. Steps in one wave run in separate worktrees.

| Wave | Steps | Shared touch-points and how to keep them conflict-free |
|---|---|---|
| W1 | 03 | Alone — everything later builds on it. It also lands the parallel-execution tooling below. |
| W2 | 03b ‖ 04 | Different modules (`model` vs `catalog`). Prompt files are distinct files. `application.yml`: each step adds only its own prefix block. UI: 03b edits the Settings "Models" panel and the call-log detail, 04 the library and book page. `schema.ts`: regenerate (below). |
| W3 | 05 ‖ 06 ‖ 10 | **Book page** (05 "Read" action, 06 processing panel, 10 tags/categories/reading state): the book page renders an ordered list of section components contributed by features (`features/<f>/bookPageSection.tsx`, registered in one array) — each step adds one line. **Routes/nav**: each feature exports its routes and nav items from `features/<f>/routes.tsx`, aggregated in `app/routes.tsx` with one line per feature. **`/api/books/{id}/pages`**: 05 creates it behind a `PageLabelSource` interface with the PDF-label implementation; 06 merges after 05 and only adds the inferred-label implementation. 10 extends `book_card` (owned by 04, untouched by 05/06). |
| W4 | 07 ‖ 11 | `processing` vs `organization`; UI reader sidebar vs collections sidebar section (nav registry line). Low risk. |
| W5 | 08 | Alone (critical path). |
| W6 | 09 ‖ 12 | 09: `model` batch vendors + stage SPI batch mode in `processing`; 12: `retrieval` + reader highlight. Disjoint. |
| W7 | 10b ‖ 13 ‖ 18 | **Stages**: 10b (`CLASSIFY`) and 18 (`EXTRACT_KNOWLEDGE`, `LINK_KNOWLEDGE`, `OVERLAP`) are self-registering stage beans that declare their predecessors (architecture §5.2) — no shared stage list. **`knowledge` module**: 10b works in `knowledge.classify`, 18 in `knowledge.graph`/`knowledge.overlap`. **Readiness**: only 18 touches `discoveryReadyAt`. 13 is the new `conversation` module + UI, disjoint. **Decision files**: each step adds its own files; the stub `StubDecider` beans are discovered by component scan (no shared registry). |
| W8 | 14 ‖ 15 ‖ 19 (‖ 21) | 14: reader + citation panel; 15: conversation view, composer, history in `AnswerService`; 19: new `discovery` module and UI, plus one "What should I read next?" action in the conversation view — added as a message-action registry entry, not by editing the view's layout. 21 (Settings "Embedding spaces", vendor switching) is disjoint and floats between W8 and W9 to keep at most three developers busy. |
| W9 | 16 | Alone (besides a floating 21): rewrites `AnswerService` intent handling and the composer, which 15 just changed and 17 will change. |
| W10 | 17 | Alone (same reason). |
| W11 | 20 | Alone (depends on 17 and 19). |
| W12 | 22 | Alone. |

Honest assessment: the critical path 03 → 04 → 06 → 07 → 08 → 12 → 13 → 15 → 16 → 17 → 20 → 22 is inherently
sequential (text → sections → chunks → retrieval → answers → intents → comparison). Parallelism roughly halves the
number of sequential slots (24 steps in 12 waves) with at most three concurrent developers; the real saving is smaller
because waves are as slow as their largest step and merges/rebases cost time. W9–W12 gain nothing from more people.
Further splitting (e.g. service/UI halves of 13 against an agreed SSE contract) is not recommended: the contract is
the hard part of those steps, and a split would move the risk into the merge. One optional split is worth knowing:
09's vendor half (Anthropic/OpenAI batch mappers, `model_batch`, poller — `model` module only) depends only on 03 and
could run in W2–W4; since 09 is off the critical path now, it is not planned.

### Mechanics

- **Worktrees and branches.** Each parallel developer works in its own worktree on a branch from the current default branch `master`:
  `git worktree add D:\projects\PERSONAL-LIBRARY\worktrees\step-07 -b step-07 master`. Before hand-off the developer
  rebases onto the latest `master` and passes the full DoD in the worktree. The lead merges branches in ascending step
  order (`03b` before `04`, `10b` after `10`), runs the DoD on `master` after each merge, then removes the worktree. Other
  open branches of the wave rebase onto the new `master`.
- **Flyway numbering — reserved range per step.** Migration files are named `V<code>_<seq>__<description>.sql` with
  `code` = step number × 10, + 5 for a "b" step (Step 03 → `V030_1__…`, 03b → `V035_1__…`, 04 → `V040_1__…`,
  10b → `V105_1__…`, 22 → `V220_1__…`). Flyway reads this as version `30.1`, `35.1`, … — numeric, so versions sort in
  step order and two branches can never pick the same number. Steps 01–02 used `V1`–`V4`; any further migration from
  a Step 01/02 fix stays below 30. **Out-of-order stays disabled** (`spring.flyway.out-of-order=false`, the default),
  everywhere. Consequence: `master` must only ever receive migrations in ascending order, which merging in step order
  guarantees. If the lead needs to merge a higher step first (e.g. 10 is ready long before 05), the lower-numbered
  branch, when it is merged later, first renames its unmerged migrations into a free code above `master`'s highest
  version — allowed only because unmerged migrations have never run against a persistent database. The owner's
  **real database is migrated only from `master`**: a migration applied there is permanent; one that later disappears,
  moves or changes checksum makes Flyway validation fail and the service refuse to start until the history is repaired
  by hand. Hence the script guard below. Testcontainers and e2e databases are throwaway, so branches never harm them.
- **Flyway numbering after an out-of-step-order merge (in force).** Step 10 was merged before Steps 07–09, so
  `master`'s highest applied version is above their reserved ranges. Rule from now on, for every branch: at hand-off,
  after merging `master`, compare your unmerged migration versions with the highest version on `master`
  (`ls src/main/resources/db/migration` plus Java migrations under `db/migration`). If any of yours is lower, rename
  yours to `V<code>_<seq>__…` with `code` = the highest code on `master` + 1 (keeping your own sequence numbers), and
  re-run the full verification. Never rename a migration that is already on `master`.
- **`schema.ts` is generated, never hand-merged.** On a conflict take `master`'s version, then run
  `.\gradlew.bat test --tests "*OpenApiSpecExportTest"` and `npm run api:generate` and commit the result. After every
  merge the lead's DoD run includes `npm run api:check`, which fails if the committed file is stale.
- **Append-only shared files** (`documentation/index.md` lists, repo `CLAUDE.md` command table,
  `gradle/libs.versions.toml`, `.env.example`): add lines, never reorder existing ones; conflicts are resolved by
  keeping both sides.
- **Test infrastructure on one machine.**
  - Testcontainers runs are already isolated (random ports, per-JVM containers); each worktree has its own Gradle
    `build/` directory. Limit concurrent `gradlew check` runs to about three (CPU/RAM, `largeFileTest`).
  - **e2e instances.** `e2e.ps1 -Instance <name>` (added in Step 03) runs compose project `pl-e2e-<name>` with HTTP port
    `18100 + code` and Postgres port `55500 + code` (Step 07 → 18170 / 55570) and data directory
    `<data root>\e2e-instances\<name>\e2e`, where `<data root>` is the `personal-library-data` directory next to the
    **main** checkout, resolved via `git rev-parse --path-format=absolute --git-common-dir` (so it is the same for every
    worktree). On a branch named `step-*` the instance defaults to the branch name, so a worktree cannot accidentally
    use the shared `pl-e2e` stack. Without an instance (on `master`) everything stays as today (`pl-e2e`, 18080, 55433,
    `personal-library-data\e2e`). The leaf-must-be-`e2e` wipe guard is kept.
  - **Merge gate.** The authoritative e2e run is the lead's serialised run on `master` after each merge (default
    instance). Worktree runs are the developer's own check.
  - **No real-stack use from worktrees.** `up.ps1` and `recreate.ps1` refuse to run when the current branch is not
    `master` (override `-AllowNonMaster` for deliberate use with a non-real `PL_DATA_DIR`), because `compose.yaml` has a
    fixed project name `personal-library` and the real data directory — a worktree would replace the owner's
    containers and could migrate the real database with unmerged migrations. For a dev loop in a worktree, start an
    instance with `e2e.ps1 -Instance <name> -KeepRunning` and point `bootRun` at its Postgres port.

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

## Step 03 — Model layer I: vendors, generation prompts, gateway, call log

**Goal:** a vendor-agnostic, fully logged model layer for generation (and the embedding port) with file-based
prompts, usable by later steps; tests use the stub. The classification role is designed in from the start (roles,
`role` frontmatter key, call-log columns) but its port and adapters land in Step 03b.

**In scope**
- `model` module per architecture §8: `VendorRegistry` with vendor **roles** (generation / classification /
  embeddings; vendors anthropic, openai, stub here; `typesafe` is registered in 03b, voyage in 08), Spring AI
  auto-configuration disabled for every model type (`spring.ai.model.chat=none`, `…embedding=none`,
  `…decision=none`, …), clients built only when keys exist; `ModelCatalog` with capabilities (effort levels,
  temperature support, structured output, tools); resolution order of architecture §8.3 (request override > role
  switch `personal-library.models.roles.<role>` > frontmatter > substitution **only when the key is absent**,
  `strict-vendors` switch; a present-but-rejected key fails, no substitution).
- `PromptRepository`: Markdown + YAML frontmatter (`id, version, role, vendor, model, effort, max-tokens,
  output-schema, variables`), JMustache rendering, reads `PL_PROMPTS_DIR` with classpath fallback, hash check per use
  (hot reload), invalid edit keeps last valid revision and reports error; `prompt_revision` table. The repository is
  role-aware: it loads `role: classification` files too but only validates the shared core keys here (03b adds the
  decision-file validator), so decision files can be added later without changing this code path.
- `GenerationGateway` (`complete`, `stream`, `withTools`), `EmbeddingGateway` (`embed`), `BatchGateway` interface for
  generation (stub implementation only here; real vendors in step 09). Effort mapping (Anthropic
  `output_config.effort`, OpenAI `reasoning_effort`), temperature only when supported (else recorded in
  `parameters.ignored`), structured output via JSON schema.
- `llm_call` table (all columns of architecture §8.6, including `result jsonb` and mode `DECISION`, so 03b adds no
  migration to it) and `LlmCallLog` written by the gateway for every call (online, stream, embeddings, batch items),
  with trace ids (`TraceContext`), token usage, latency, requested vs effective vendor/model, prompt revision.
- Stub vendor: `StubResponder` beans keyed by prompt id (discovered by component scan, no central registry);
  deterministic hashed embeddings; prompt contract test requires a responder for every generation prompt.
- A first real prompt `system/ping.md` (used by a "Test model" button) so the layer is exercisable.
- API: `GET /api/models` (availability per vendor and role), `GET /api/prompts`, `GET /api/prompts/{id}/revisions`,
  `GET /api/llm-calls` (filters: purpose, prompt, role, vendor, model, book, conversation, trace, status, date),
  `GET /api/llm-calls/{id}`, `POST /api/models/test`.
- UI: `/system/llm-calls` list + detail (request, response, tokens, trace, prompt id + version, link to revision,
  substitution badge), `/settings` "Models" panel (vendor availability per role, substitutions, test button), prompt
  registry list with validation errors. Feature routes/nav are registered per feature (`features/<f>/routes.tsx`
  aggregated in `app/routes.tsx`) — the convention parallel steps rely on.
- Compose: bind-mount `personal-library-service/src/main/resources/prompts` to `/app/prompts` (read-only),
  `PL_PROMPTS_DIR=/app/prompts`; `PL_MODEL_PROFILE=stub` supported.
- **Rename the Jev placeholders from Step 01** (they assumed an OpenAI-compatible API that does not exist): replace
  `PL_JEV_BASE_URL` and `PL_JEV_API_KEY` by the single `PL_TYPESAFE_API_KEY` (no base-URL variable; the TypeSafe base
  URL is the property `personal-library.vendors.typesafe.base-url`) in:
  - `personal-library-application\compose.yaml` (service environment: `PL_TYPESAFE_API_KEY: ${PL_TYPESAFE_API_KEY:-}`)
  - `personal-library-application\.env.example`
  - `personal-library-application\scripts\common.ps1` (list of user-scope keys loaded)
  - `personal-library-application\documentation\compose\topology.md` (environment table)
  - repo `CLAUDE.md` ("API keys" paragraph: `PL_ANTHROPIC_API_KEY`, `PL_OPENAI_API_KEY`, `PL_VOYAGE_API_KEY`,
    `PL_TYPESAFE_API_KEY`)
  This changes Step 01 artefacts but not Step 01's behaviour (the variables were placeholders, never read).
- **Parallel-execution tooling** (see "Parallel execution"): `e2e.ps1 -Instance <name>` (project `pl-e2e-<name>`,
  ports `18100 + code` / `55500 + code`, data dir `<data root>\e2e-instances\<name>\e2e` resolved from the main
  checkout via `git rev-parse --git-common-dir`; defaults to the branch name on `step-*` branches; unchanged
  behaviour on `master`); `up.ps1` and `recreate.ps1` refuse to run off `master` unless `-AllowNonMaster`. Flyway file naming
  `V<code>_<seq>__…` documented; this step's migrations are `V030_*`.
- Opt-in `liveTest` Gradle task (tag `live`): generation ping per configured vendor; skipped when keys are absent.

**Out of scope:** the classification port, decision files and decision adapters (step 03b), batch vendors (step 09),
the Voyage adapter and embedding spaces (step 08), space switching (step 21).

**Requirements:** R11.1 (Spring AI), R12.1 (provider roles; Anthropic for generation), R12.2 (OpenAI switch for
generation), R12.3, R12.4, R12.5, R12.6, R12.7.

**Acceptance criteria**
- Unit: `PromptFrontmatterParserTest`, `PromptRenderingTest` (undeclared variable fails), `VendorResolutionTest`
  (override > role switch > frontmatter > substitution; substitution only for an absent key; strict mode fails),
  `EffortAndTemperatureMappingTest`.
- Integration: `PromptHotReloadIT` (edit a prompt file in a temp `PL_PROMPTS_DIR` → next call uses new body and new
  `prompt_revision`; invalid edit keeps previous), `LlmCallLogIT` (complete/stream/embed each write one row with tokens,
  trace id, prompt revision), `MissingKeysStartupIT` (no keys → app starts, `/api/models` shows unavailable vendors),
  `PromptContractTest`.
- UI: `LlmCallList.test.tsx`, `LlmCallDetail.test.tsx`.
- Scripts: `e2e.ps1 -Instance t1` and the default run can be up at the same time (different project, ports, data
  dir); `up.ps1` on a `step-*` branch refuses.
- No file in the repo mentions `PL_JEV_` any more (outside `delivery/`).
- Verify: with real keys in `.env`, `docker compose up -d --build`, press "Test model" for anthropic and openai in
  Settings, see two rows in Model calls with tokens; edit `prompts/system/ping.md` on the host (bump `version`), test
  again without rebuilding → new version shown.

**Docs:** service `model/vendors-and-substitution.md`, `model/prompts.md` (format, location, hot reload, how to add a
prompt), `model/llm-call-log.md`, `model/stub-vendor.md`; UI `features/system-llm-calls.md`; application
`compose/configuration.md` (keys incl. `PL_TYPESAFE_API_KEY`, model profile, prompts mount),
`compose/topology.md` (env table), `testing/parallel-e2e.md` (instances, ports, data dirs, script guards); repo
`CLAUDE.md` (keys, `-Instance`, worktree rule).

**Depends on:** 01

---

## Step 03b — Model layer II: classification decisions (TypeSafe Jev, OpenAI Decisions API)

**Goal:** classification is a first-class, typed capability: a decision port with yes-no / choice / score answers
carrying probabilities and thresholds, driven by editable decision files, served by TypeSafe Jev (requested) and the
OpenAI Decisions API (alternative/substitute) as peers, fully logged; tests use a stub decision model.

**In scope**
- `ClassificationGateway.decide(DecisionCall) → DecisionOutcome` with the typed results of architecture §8.5.1
  (`YesNo`, `Choice`, `Score`, `Refused`; `accepted` from file thresholds; `itemKey` mapping for `for-each` questions;
  versioned `model()`), implemented as `SpringAiClassificationGateway` over Spring AI 2.1 `DecisionModel`.
- Vendor `typesafe` in `VendorRegistry`: dependency `org.springframework.ai:spring-ai-systemone` (BOM-managed),
  `SystemOneClient` + `SystemOneDecisionModel` built programmatically when `PL_TYPESAFE_API_KEY` is present; base URL
  property `personal-library.vendors.typesafe.base-url` (default `https://api.typesafe.ai`); two retry profiles
  (background / interactive, §8.5.1); concurrency limiter. Default model in decision files: **`jev-1.14.0`** (pinned).
- OpenAI decisions: `OpenAiDecisionModel` (in `spring-ai-openai`, already a dependency) with `gpt-6-luna`, built when
  `PL_OPENAI_API_KEY` is present; same retry profiles and limiter. Substitution default
  `personal-library.models.substitutions.typesafe = openai/gpt-6-luna` (only when the TypeSafe key is absent); role
  switch `personal-library.models.roles.classification` for a deliberate switch to OpenAI.
  Fallback if a Spring AI decision implementation has a blocker: a small `RestClient` for `/v1/systemone` and/or
  `openai-java`'s `decisions().create()` behind the same `DecisionModel` interface — record the reason in
  `model/classification.md`.
- Decision files (architecture §8.5.2): frontmatter `questions` (`type yes-no|choice|score`, `criteria`, `options`,
  `options-from` + `option-name`/`option-description`, `levels`, `for-each`, `abstain`, `accept-at`,
  `accept-at-by-vendor`, `min-level`), body sections `## State` and `## Question <name>`; validator with the portable
  limits (choice 2–255, score 2–10); same `prompt_revision` tracking and hot reload as generation prompts.
- Request sizing and splitting (token estimate, TypeSafe 64k/32k, OpenAI ≤ 400 questions), error mapping
  (`VENDOR_AUTH_FAILED`, `DECISION_REQUEST_INVALID`, `DECISION_TOO_LARGE`, `DECISION_TOO_MANY_OPTIONS`), batch
  rule: decisions always online (no `BatchGateway` path).
- Call log: one `llm_call` row per vendor request, mode `DECISION`, `model_requested` vs `model` (answering version),
  `usage.input_tokens`/`output_tokens` (OpenAI cached tokens into cache-read), vendor-neutral `request` and typed
  `result` jsonb, `prompt_revision_id`/`prompt_version` of the decision file, thresholds and `split k/n` in
  `parameters`.
- Stub: `StubDecisionModel` (generic lexical scoring) + `StubDecider` beans per decision id; prompt contract test
  covers decision files.
- First decision file `system/ping-decision.md` (one yes-no, one choice, one score question) for the Settings
  "Test model" button, which now tests each vendor per role (anthropic/openai generation; typesafe/openai decisions).
- UI: call-log detail renders decision rows (questions, probabilities, chosen option/level, accepted badge, requested
  vs answering model); Settings "Models" shows the classification vendor, pinned model and substitution state.
- `liveTest` additions (tag `live`, skipped without keys): `TypeSafeDecisionLiveTest` (`PL_TYPESAFE_API_KEY`; ping
  decision with all three types; asserts `model` = `jev-1.14.0` and a logged row with input tokens),
  `OpenAiDecisionLiveTest` (`PL_OPENAI_API_KEY`; same decision file on `gpt-6-luna`).

**Out of scope:** any domain decision (they arrive with the steps that use them: 07, 10b, 13, 15, 16, 17, 18, 20).

**Requirements:** R12.1 ("Jev" for classification), R12.2 (switch to OpenAI for classification decisions), R12.3,
R12.4, R12.5 (decision files are prompts), R12.6, R12.7.

**Acceptance criteria**
- Unit: `DecisionFileParserTest` (all keys; limits; missing body section; bad `abstain`), `DecisionRenderingTest`
  (`for-each` + `options-from` expansion, item-key mapping), `DecisionAcceptanceTest` (thresholds per type,
  `accept-at-by-vendor`, refusal), `DecisionSplittingTest` (budget split, 400-halving), `ClassificationVendorResolutionTest`
  (typesafe key absent → openai/gpt-6-luna; key present → typesafe; role switch → openai; strict mode fails).
- Wire contract (architecture §12; local mock HTTP server, real Spring AI models): `TypeSafeDecisionContractTest`
  (request body for `ping-decision` equals golden JSON — `model`, `state`, `questions{name:{type noul|choice|score,
  instructions, criteria}}`; validates against the vendored TypeSafe OpenAPI snapshot; documented response example →
  typed result incl. fractional score and `model` `jev-1.14.0`; 429 with `retry-after` retried; 529 retried; 401 →
  `VENDOR_AUTH_FAILED`; 422 → `DECISION_REQUEST_INVALID`; 400 `max_tokens_exceeded` → split), and
  `OpenAiDecisionContractTest` (same decision file → `POST /v1/decisions` with `input` and `questions[{type
  predicate|choice|score, name, instructions, choices[{value, description}] | levels[{label, description}]}]`;
  documented response with `probabilities` arrays and a `refusal` answer mapped).
- Integration: `DecisionCallLogIT` (stub decision → one `DECISION` row with prompt revision, typed `result`, tokens),
  `DecisionHotReloadIT` (edit `accept-at` → new revision, new acceptance), `PromptContractTest` (decision files).
- UI: `LlmCallDetailDecision.test.tsx`.
- Verify: with real keys, Settings "Test model" for typesafe and openai decisions → two `DECISION` rows; the
  typesafe row shows requested `jev-1.14.0` = answering `jev-1.14.0`; with `PL_TYPESAFE_API_KEY` unset the same test
  shows the substitution to `openai/gpt-6-luna`.

**Docs:** service `model/classification.md` (port, typed results, thresholds, splitting, batch rule, vendors),
`model/decision-files.md` (format, examples, how to add a decision), `model/vendors-and-substitution.md` (typesafe,
OpenAI decisions, role switch), `model/stub-vendor.md` (stub decisions); UI `features/system-llm-calls.md` (decision
rows); application `compose/configuration.md` (`PL_TYPESAFE_API_KEY`).

**Depends on:** 03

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
  restart recovery, stage SPI (`key / after / prepare / runOnline / toBatchRequests / applyBatchResults`; stages are
  self-registering beans that declare their predecessors, DAG validated at startup — architecture §5.2), per-book
  status aggregation into `Book.indexingStatus`.
- Stages: `EXTRACT_TEXT` (`book_page` with global char offsets, deterministic settings, `extractor_version`,
  `NO_TEXT_LAYER` detection — a deterministic character-count rule, deliberately not a model decision),
  `PAGE_LABELS` (PDF labels → header/footer number fitting → none; `label_source`), `TOC_LOCATE` (user range wins;
  else outline usable; else front/back page scoring). The scorer returns its ranked candidate runs with scores and
  an `ambiguous` flag (top score below threshold or two runs within a margin); in this step the best run is used —
  step 07 adds the decision tie-break.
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

**Depends on:** 04 (merge after 05: both touch `/api/books/{id}/pages`)

---

## Step 07 — TOC parsing and section tree

**Goal:** chapters and sections the TOC lists are found and navigable in the reader.

**In scope**
- `TOC_PARSE` stage with prompt `processing/toc-parse.md` (generation role, `claude-haiku-5-5`, structured output:
  entries with title, level, printed page label — no kind) — online execution only here; skipped when the outline is
  used.
- TOC page tie-break (classification, **yes-no**): when `TOC_LOCATE`'s result is `ambiguous`, decision
  `processing/toc-page.md` — one request, state = the ≤ 6 candidate pages' text, questions `isContents` and
  `continuesContents` per page (`for-each`); accepted pages form the TOC run, otherwise the scorer's best run stays.
  Never called when the user supplied TOC pages or the outline is used (R3.2).
- `SECTION_MAP` stage: printed → PDF page via labels or offset fit, heading refinement, `section` tree with char
  ranges, fallbacks (outline, font-size headings, synthetic sections). Section kind (classification, **choice** per
  entry): decision `processing/section-kind.md` — one request per book, state = the entry list with levels, options
  `CHAPTER|SECTION|PART|FRONT_MATTER|BACK_MATTER|APPENDIX`; below threshold a keyword/level heuristic decides. Applies
  to TOC-, outline- and heading-derived trees alike.
- `GET /api/books/{id}/sections`.
- UI: reader TOC sidebar from sections (click → page), book page TOC list with printed and PDF pages.

**Out of scope:** chunking (08).

**Requirements:** R2.6, R3.1/R3.2 (user TOC pages used, model not asked to find them).

**Acceptance criteria**
- Unit: `SectionMapperTest` (TOC at back with offset, missing labels, nested levels, fallbacks),
  `SectionKindHeuristicTest` (fallback below threshold).
- Integration: `TocParseStageIT` (stub responder parses fixture TOC; `llm_call` row), `OutlineFallbackIT`,
  `SectionTreeForTocAtBackIT`, `AmbiguousTocPageDecisionIT` (fixture with two contents-like runs → one `DECISION` row,
  stub decider picks the real TOC; user TOC pages → no decision call), `SectionKindDecisionIT` (bibliography/index
  entries → `BACK_MATTER`; one request per book).
- UI: `TocSidebar.test.tsx`.
- Playwright: `toc.spec.ts` — fixture with TOC at back; click chapter 3 in sidebar → reader shows its first page.
- Verify: real book with TOC at the back; sidebar chapters jump correctly.

**Docs:** service `processing/toc-and-sections.md` (incl. the two decisions); UI `features/reader.md` (TOC section).

**Depends on:** 03b, 05, 06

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
- Stage SPI used in BATCH mode for `TOC_PARSE` and `EMBED` (Voyage embeddings run online). Classification decisions
  always run online in both modes (neither TypeSafe nor the OpenAI Decisions API offers batch — architecture §8.5.1):
  e.g. `SECTION_MAP`'s section-kind decision runs online after the `TOC_PARSE` batch results are applied.
  `BatchGateway` rejects decision calls.
- `POST /api/books/{id}/indexing {mode}` to switch mode for not-yet-submitted stages.
- UI: processing panel shows "Awaiting batch (submitted 12:04, vendor anthropic)"; library badge "Indexing pending
  (batch)".

**Requirements:** R5.1 (batch choice), R5.2, R5.3.

**Acceptance criteria**
- Integration: `BatchIndexingIT` (stub latency → book catalog-ready and readable while `AWAITING_BATCH`; after poll →
  chat-ready; section-kind `DECISION` row is `ONLINE`-transport, not batched), `BatchResultMatchingIT` (out-of-order
  results), `BatchPartialFailureIT`, `SwitchModeIT`.
- Unit: `AnthropicBatchRequestMapperTest`, `OpenAiBatchJsonlMapperTest` (request shapes, no network).
- Playwright: `batch-indexing.spec.ts` — upload with BATCH, reader opens while pending, badge flips to ready.
- Verify (live, optional): upload a small real book in BATCH with real keys; batch IDs visible in Model calls; ready
  within the vendor's batch window.

**Docs:** service `model/batch.md`, `processing/pipeline-and-jobs.md` (batch mode section); UI
`features/book-processing.md`.

**Depends on:** 08

---

## Step 10 — Library organisation and catalog search

**Goal:** browse, search and organise the library: favourites, reading status, user tags, categories and
subcategories, authors. Model-free; model tags and category assignment follow in step 10b.

**In scope**
- `organization`: `ReadingState`, tags CRUD (name, description, `origin`) + book tags (`source`, `confidence`,
  `rejectedByUser` columns present from the start), two-level `Category` tree + book categories.
- `CatalogCriteria` (text, author, tags, categories, reading status, favourite, language, year range, readiness) and
  `GET /api/books?criteria` over `book_card` (FTS + trigram on title/author); `book_card` kept current by event
  listeners.
- Authors: `GET /api/authors` (with counts), `GET /api/authors/{id}`.
- UI: search bar + filter drawer (criteria editor), favourite toggle, reading-status menu, tag editor (shows the
  source of each tag, so model tags from 10b appear distinguished and removable without UI changes), category tree
  editor and browse `/categories/:id`, author browser `/authors`.

**Requirements:** R3.3 (user tags), R6.2, R6.3, R6.5, R6.6 (user-organised categories).

**Acceptance criteria**
- Unit: `CategoryDepthTest`, `CatalogCriteriaSqlTest`.
- Integration: `CatalogSearchIT` (text, fuzzy title, filters), `TagsAndCategoriesIT`, `AuthorBrowseIT`.
- UI: `CriteriaEditor.test.tsx`, `TagEditor.test.tsx`, `CategoryTree.test.tsx`.
- Playwright: `organize.spec.ts` — favourite, set READING, add tag, assign subcategory, filter by it.

**Docs:** service `organization/tags-categories.md`, `organization/reading-state.md`, `catalog/catalog-search.md`;
UI `features/organization.md`, `features/search.md`.

**Depends on:** 04

---

## Step 10b — Model tags and category assignment (CLASSIFY stage)

**Goal:** the model identifies tags alongside the user's and assigns books to existing categories, using generation
only where new text is needed and typed decisions for everything that is a choice.

**In scope**
- `CLASSIFY` stage in `knowledge.classify` (after `EMBED`; SYNC and BATCH), writing through the organization API.
  Book profile (state) assembled from title, authors, description, TOC outline and the opening chunks, budgeted to
  ≤ 24k estimated tokens.
- Flow (architecture §8.5.3, "Open vocabulary"):
  1. Generation `organization/propose-tags.md` (`claude-haiku-5-5`, structured: ≤ 8 `{label, description}` plus an
     optional proposed category path) — the only generation call; goes into the vendor batch in BATCH mode.
  2. Decision `organization/tag-canonical.md` — **choice** per proposal among ≤ 20 trigram-nearest existing tags +
     `NEW` (`abstain: NEW`).
  3. Decision `organization/book-tags.md` — **yes-no** per candidate (`for-each` over the full existing vocabulary +
     surviving new labels; split across requests when large); accepted → `BookTag(source=MODEL, confidence)`; new
     labels created with `origin MODEL`; `rejectedByUser` tags are never re-added.
  4. Decision `organization/book-category.md` — **choice** among top-level categories + `NONE`, then (second request)
     **choice** among the chosen category's subcategories + `NONE`; accepted → `BookCategory(source=MODEL,
     confidence)`; `NONE`/below threshold with a proposed path → `CategorySuggestion(OPEN)`.
  In BATCH mode steps 2–4 run online in `applyBatchResults`.
- `category_suggestion` table; API `GET /api/category-suggestions`, `POST /api/category-suggestions/{id}/accept|dismiss`
  (accept creates the category/subcategory and assigns the book).
- UI: tag editor shows model tags with confidence; book page "Suggested category" chip (accept/dismiss); a
  "Re-classify" action.

**Requirements:** R3.3 (model-identified tags alongside custom tags), R6.5 (tags), R6.6 (categories assigned/suggested),
R12.1 (Jev for classification).

**Acceptance criteria**
- Unit: `TagCanonicalisationTest` (proposal mapped onto an existing tag vs `NEW`), `BookProfileBudgetTest`.
- Integration: `ClassifyStageIT` (both modes; model + user tags coexist; user removal of a model tag sticks on re-run;
  one generation row + decision rows per run; BATCH: generation batched, decisions `DECISION` rows online),
  `CategoryAssignmentIT` (existing subcategory chosen; `NONE` → suggestion; accept creates and assigns),
  `LargeVocabularySplitIT` (vocabulary beyond one request's budget → several `DECISION` rows, `split k/n`).
- UI: `CategorySuggestion.test.tsx`, `TagEditor.test.tsx` (model tag with confidence).
- Playwright: `classify.spec.ts` — upload a sample book, model tags appear alongside the user tag, accept a category
  suggestion, filter by it.
- Verify (live): with `PL_TYPESAFE_API_KEY`, classify a real book; Model calls shows `jev-1.14.0` decision rows with
  probabilities; with the role switch `roles.classification=openai/gpt-6-luna` the same run logs OpenAI decisions.

**Docs:** service `knowledge/classification-stage.md` (flow, decisions, thresholds, how to tune),
`organization/tags-categories.md` (model tags, suggestions); UI `features/organization.md`.

**Depends on:** 03b, 07, 09, 10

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

**Depends on:** 05, 08, 11

---

## Step 13 — Conversations with grounded answers and citations

**Goal:** ask questions in a conversation with independent source scope and grounding mode, choose model/effort/
temperature, and get streamed answers whose claims link to citations with full bibliographic detail.

**In scope**
- `conversation` aggregate + message tree tables (architecture §10), settings snapshot with resolved scope.
- `AnswerService` for intents `ANSWER` and `EXPLAIN` (plain language): prompts `answer/answer.md`,
  `answer/explain.md`, grounding prompts `answer/grounding-strict.md`, `-library-first.md`, `-general.md`; passage
  labelling; SSE streaming (`passages`, `delta`, `citation`, `done`, `error`) via `POST /api/conversations/{id}/messages`.
- Passage relevance filter (classification, **yes-no** per passage): decision `answer/passage-relevance.md`, state =
  the question; default on in `STRICT_LIBRARY`, configurable per conversation `RetrievalSettings`; keeps ≥ 3 passages.
- Marker parsing, `<gk>` spans, strict-mode support check (classification, **yes-no** ×2 per sentence): decision
  `answer/claim-support.md`, state = labelled passages, questions `substantive` and `supported` per sentence →
  flagged sentences trigger a single repair pass (generation); flags that survive are stored in
  `message.unsupported_claims` and shown. `Citation` construction with snapshots, gaps and `ExcerptPolicy`, highlight
  rectangles persisted at completion. Decision calls use the interactive retry profile.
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
  `ExcerptPolicyTest`, `StrictModeCheckTest` (decision outcomes → flagged sentences: uncited substantive, cited but
  unsupported, non-substantive ignored).
- Integration: `AskQuestionIT` (SSE sequence; message + passages + citations persisted; `llm_call` rows linked to
  message and trace, incl. the `DECISION` rows), `ScopeAndModeIndependenceIT` (selected-books × strict uses only those
  books; library × general marks gk), `StrictModeRepairIT` (stub decider flags a sentence → repair call with
  `parent_call_id`), `PassageRelevanceFilterIT`, `UnsupportedTemperatureIT` (recorded as ignored),
  `CitationSnapshotIT` (printed page vs PDF page for offset fixture: printed 23 ↔ PDF 41).
- UI: `Composer.test.tsx`, `StreamedAnswer.test.tsx` (SSE parser), `CitationChip.test.tsx`.
- Playwright: `ask.spec.ts` — ask in book scope, strict mode; citation chip shows both page numbers; clicking opens
  reader at PDF page.
- Verify (live): real keys, ask a question about a real book; Model calls shows prompt `answer/answer` version and model.

**Docs:** service `conversation/model.md`, `conversation/answering-and-grounding.md` (incl. relevance filter and
support check), `conversation/citations.md`; UI `features/conversations.md`, `features/citations.md`.

**Depends on:** 03b, 12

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
- Follow-up handling: history = path to parent; classification gate (**yes-no**) `answer/needs-context.md` ("does the
  question depend on the conversation?"; condense unless clearly standalone) before the generation rewrite
  `answer/condense-query.md` (both logged); scope respected (changing conversation scope applies to subsequent
  messages only, snapshot per message).
- `POST /api/messages/{id}/regenerate {settings}` (new ASSISTANT sibling), branching (USER message with earlier parent),
  `PUT /api/conversations/{id}/active-leaf`, title auto-generation (`conversation/title.md`) + rename.
- UI: branch switcher ("2 / 3") on messages, "Branch from here", "Regenerate…" dialog with retrieval settings (topK,
  per-book quota, search mode, neighbour expansion, rewrite) and model settings, conversation list with reopen.

**Requirements:** R7.12, R8.4.

**Acceptance criteria**
- Unit: `MessageTreeTest` (path, siblings, active leaf).
- Integration: `FollowUpRespectsScopeIT`, `StandaloneFollowUpSkipsCondenseIT` (decision says standalone → no
  condense call), `RegenerateWithDifferentRetrievalIT` (different passages recorded, original kept), `BranchIT`.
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
- Intent routing (classification, **choice**): composer default "Auto" → decision `answer/route-intent.md` (options =
  the intents implemented so far; `COMPARE` is added by step 17), below threshold → `ANSWER`; `message.intent_source
  USER|ROUTED`; the UI shows the routed intent and lets the user re-ask with another intent.
- Settings UI: explanation language. Composer: intent selector ("Auto" + explicit intents) with intent-specific inputs.

**Requirements:** R8.1 (summaries), R8.2.

**Acceptance criteria**
- Unit: `IntentRoutingTest` (accepted choice → intent; low confidence → `ANSWER`; explicit intent never routed).
- Integration: `SummarizeStageIT` (both modes), `SummaryIntentIT` (chapter summary cites chunks of that chapter only),
  `RoutedIntentIT` (stub decider routes a "summarise chapter 3" question to `SUMMARIZE`; `intent_source = ROUTED`),
  `TranslateExplainIT` (prompt receives user language; fixture with German passage), `ResearchToolLoopIT` (stub
  scripted tool calls; out-of-scope book requests rejected; all tool passages labelled and citable), `ApplyIntentIT`.
- UI: `IntentSelector.test.tsx`.
- Playwright: `intents.spec.ts` (summary of a chapter shows citations).

**Docs:** service `knowledge/summaries.md`, `conversation/intents.md` (incl. routing); UI `features/conversations.md`
(intents), `features/settings.md`.

**Depends on:** 09, 13 (merge after 15: shared `AnswerService` and composer)

---

## Step 17 — Author comparison with per-author evidence

**Goal:** compare authors with definitions, assumptions, limitations and disagreements attributed individually, and
inspect each author's evidence separately.

**In scope**
- Intent `COMPARE` (requires ≥ 2 books/authors in scope): per-book quota retrieval, prompt `answer/compare.md` with
  JSON schema output, validation that every item cites passages of its own author's book, stored in
  `message.structured` + citations.
- Disagreement verification (classification, **choice** per proposed disagreement): decision
  `knowledge/position-stance.md` (options `conflicting | alternative | agreeing | unrelated`; state = the topic, each
  question carries both sides' statements and passages); only accepted `conflicting` stays in the disagreement table,
  the rest go to `structured.rejectedDisagreements`. This decision file is shared with step 20.
- `COMPARE` added to the options of `answer/route-intent.md` (routed only when ≥ 2 books/authors are in scope).
- UI: comparison view — per-author columns (definitions, assumptions, limitations, positions), disagreement table
  linking each side's citations, per-author evidence panel (tabs) listing only that author's citations, each opening
  the reader.

**Requirements:** R7.2, R8.3, R10.7, R0.1.

**Acceptance criteria**
- Unit: `CompareResultValidatorTest` (cross-author citation rejected/reassigned).
- Integration: `CompareIT` (three selected books, strict mode, only their passages; structured result persisted),
  `DisagreementVerificationIT` (stub decider labels one proposed disagreement `agreeing` → moved to
  `rejectedDisagreements`).
- UI: `ComparisonView.test.tsx`, `EvidencePanel.test.tsx`.
- Playwright: `compare.spec.ts` — compare two sample books strict; open a citation from each author's panel.

**Docs:** service `conversation/comparison.md`; UI `features/comparison.md`.

**Depends on:** 16 (intent selector and routing; summaries optional input); merge after 14

---

## Step 18 — Knowledge graph and references; discovery readiness

**Goal:** extract concepts, positions, relations and explicit work references during indexing; link them across the
library; mark books ready for discovery.

**In scope**
- `EXTRACT_KNOWLEDGE` stage (per section batch; `knowledge/extract-knowledge.md`, structured: concepts with mention kind
  and author statement, relations, work references with mention spans) in sync/batch.
- `LINK_KNOWLEDGE` stage: concept canonicalisation — concept embeddings shortlist ≤ 20 nearest existing concepts per
  new concept, then classification (**choice** per new concept, `options-from` the shortlist + `NEW`)
  `knowledge/merge-concepts.md`; reference resolution to owned books — title/author fuzzy candidates, then
  classification (**choice** per reference among candidates + `NONE`) `knowledge/resolve-reference.md`.
- `OVERLAP` stage: chunk ANN against other discovery-ready books (local) → candidate section pairs; top pairs confirmed
  by classification `knowledge/section-overlap.md` (**score** rubric `unrelated / same-topic / overlapping /
  near-duplicate`, `min-level: overlapping`; plus a **choice** of topic label among the pair's shared concepts +
  `OTHER` → heading-based label) → `book_overlap`, `section_overlap` → `discoveryReadyAt`; recompute pairs when a new
  book becomes ready. No generation call in this stage.
- Mention kind and relation type remain part of the `EXTRACT_KNOWLEDGE` generation output (one reading pass), not
  separate decisions. All decisions run online in both modes.
- API: `GET /api/books/{id}/references` (each with mention locations → reader links), cited-by, `GET /api/concepts/{id}`.
- UI: readiness badge "Ready for discovery"; book page "References" tab (referenced works, owned ones linked, each
  mention opens the reader at the mention).

**Requirements:** R5.3 (discovery availability), R9.2 (references point back), R11.3 (knowledge graph, denormalised
records).

**Acceptance criteria**
- Integration: `KnowledgeExtractionIT` (both modes; decisions online in BATCH), `ConceptCanonicalisationIT` (aliases
  across two books merge; `NEW` creates a concept), `ReferenceResolutionIT` (fixture book B references fixture book A
  → resolved, mention page correct; `NONE` stays unresolved), `OverlapStageIT` (two books sharing a section have high
  section overlap and a shared-concept topic label; unrelated pair below `min-level` not stored), `DiscoveryReadyIT`.
- UI: `ReferencesTab.test.tsx`.
- Playwright: `references.spec.ts`.

**Docs:** service `knowledge/concept-graph.md`, `knowledge/references.md`, `knowledge/overlap.md`; UI
`features/book-page.md` (references).

**Depends on:** 03b, 09 (no longer 16: extraction needs chunks and the batch path, not summaries)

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

No classification decisions in this step (rankings come from retrieval and the graph; reasons and syntheses are
generation).

**Depends on:** 13 (conversation entry point, citations), 18

---

## Step 20 — Discovery II: alternatives, conflicts, overlap, related books

**Goal:** compare approaches across books (alternative solutions, conflicting opinions with each author's passages),
assess overlap between books, and show related books in the catalog.

**In scope**
- `alternatives` and `conflicts`: candidate statement pairs from different authors on the same concepts (concept
  mentions + retrieval per book around the problem/topic) are labelled by classification (**choice** per pair,
  `knowledge/position-stance.md` from step 17: `conflicting | alternative | agreeing | unrelated`); only accepted
  `conflicting` pairs feed the conflicts synthesis and `alternative` pairs the alternatives synthesis (generation,
  structured output grouping by author; each item with that author's passages and stated assumptions).
- Overlap view: `GET /api/discovery/overlap?bookA&bookB` (score, overlapping topics and section pairs with sample
  passages from each side); `GET /api/books/{id}/overlaps`.
- Related books: `GET /api/books/{id}/related` (overlap, shared concepts, references, same author/category — reason
  per item; before discovery readiness only author/category).
- UI: discovery tabs "Compare approaches" and "Assess overlap"; book page "Related books" and "Overlap" sections.

**Requirements:** R6.4, R9.3, R9.4.

**Acceptance criteria**
- Integration: `ConflictsIT` (fixture authors disagree; both sides with own passages; pairs labelled `agreeing` are
  not presented as conflicts), `AlternativesIT`,
  `OverlapViewIT`, `RelatedBooksIT` (reasons; works before discovery readiness).
- UI: `ConflictsView.test.tsx`, `OverlapView.test.tsx`, `RelatedBooks.test.tsx`.
- Playwright: `discovery-compare.spec.ts`.

**Docs:** service `discovery/compare-approaches.md`, `discovery/overlap-and-related.md`; UI `features/discovery.md`,
`features/book-page.md`.

**Depends on:** 10 (categories for related books), 17 (stance decision), 19

---

## Step 21 — Switching embedding spaces and vendors

**Goal:** embedding vendors can be switched with additional indexing, and the vendor switch for every role
(generation → OpenAI, classification decisions → OpenAI Decisions API, and back) is verified across the whole app. The
TypeSafe Jev adapter itself already exists since step 03b; this step adds no classification adapter work.

**In scope**
- Embedding space switching: `POST /api/embedding-spaces/{key}/activate` → `BACKFILLING` (EMBED jobs for every book in
  the chosen mode, plus concept embeddings) → `ACTIVE` when complete; retrieval keeps using the previous space until
  then; per-book chat readiness per space. Settings UI "Embedding spaces" with progress and cost note.
- Vendor switching from the UI: Settings "Models" can set the role switch (`roles.generation`, `roles.classification`)
  at runtime (persisted in `user_settings`, overriding the configuration default), with the effect shown per role
  (requested vs effective vendor/model, substitution state). Thresholds per vendor (`accept-at-by-vendor`) apply
  automatically after a classification switch.
- Live tests (tag `live`, skipped without keys): Voyage embeddings (`PL_VOYAGE_API_KEY`), OpenAI embeddings; a
  cross-role smoke that runs one generation prompt and one decision file on each vendor of its role.

**Requirements:** R12.1 (requested providers per role active by default), R12.2 (switch to OpenAI for generation and
classification decisions; "OpenAI embeddings with additional indexing" and back).

**Acceptance criteria**
- Integration: `EmbeddingSpaceSwitchIT` (stub space A → stub space B with different dimensions; retrieval uses A until
  backfill completes, then B; both indexes exist), `RoleSwitchIT` (classification switched to openai → a CLASSIFY run
  and a strict-mode answer log decisions with `vendor = openai`, `model = gpt-6-luna`, `vendor_requested = typesafe`;
  switching back restores typesafe; same for generation), `VendorAvailabilityIT` (removing `PL_TYPESAFE_API_KEY` →
  substitution shown; restoring it → substitution gone).
- UI: `EmbeddingSpaces.test.tsx`, `RoleSwitch.test.tsx`.
- Verify: Settings shows Voyage active, TypeSafe `jev-1.14.0` active for classification; switching to the OpenAI
  space backfills and back again; switching classification to OpenAI and back is visible in Model calls; without
  `PL_VOYAGE_API_KEY` the app runs on the OpenAI space.

**Docs:** service `model/vendors-and-substitution.md` (runtime role switch), `processing/embedding-spaces.md`
(switching recipe); UI `features/settings.md`; application `compose/configuration.md`.

**Depends on:** 03b, 09, 18 (concept embeddings are backfilled too)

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
  - Recreation: `docker compose -p <e2e project> down` (`pl-e2e`, or `pl-e2e-<instance>` with `-Instance`;
    containers removed, data dir kept), remove that project's `pl-cache` volume, `up -d --wait`.
  - Phase 2: open the saved conversation URL (conversation and citations present), open both citation URLs → correct
    pages with highlights; download book A and compare SHA-256 with the uploaded file.
- `-Live` switch: same scenario with `PL_MODEL_PROFILE=default` and the requested providers' real keys
  (`PL_ANTHROPIC_API_KEY`, `PL_TYPESAFE_API_KEY`, `PL_VOYAGE_API_KEY`; `PL_OPENAI_API_KEY` only for substitution or
  switching) — generation batch via Anthropic Message Batches, decisions online via TypeSafe; may take longer, timeout
  configurable — for the owner's manual acceptance run.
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

**Depends on:** 01–21 (incl. 03b, 10b)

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
| R3.3 | Custom tags alongside model-identified tags | 04, 10, 10b |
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
| R6.5 | Mark favourites, track reading status, assign tags | 10, 10b |
| R6.6 | Organise subjects into categories and subcategories | 10, 10b |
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
| R11.3 | All durable data in PG: covers, text, chunks, embeddings, knowledge graph, denormalised records, organisation, conversations | 02, 04, 06, 08, 10, 10b, 11, 13, 18 |
| R11.4 | DB volume mapped to host; data survives container recreation | 01, 14, 22 |
| R11.5 | Local files outside the volume only disposable caches | 02, 14 |
| R11.6 | After recreation, existing download and citation URLs resolve even with an empty cache | 02, 14, 22 |
| R12.1 | Providers: Anthropic general, "Jev" (TypeSafe) classification, Voyage embeddings | 03, 03b, 08, 10b, 21 |
| R12.2 | Switch to OpenAI for generation/classification decisions, and to OpenAI embeddings with additional indexing | 03, 03b, 08, 21 |
| R12.3 | All prompts are editable Markdown files in the resources directory | 03, 03b (decision files) |
| R12.4 | YAML frontmatter identifies prompt version, model and vendor | 03, 03b |
| R12.5 | Revise a prompt or its configuration and use it without recompiling | 03, 03b |
| R12.6 | A dedicated PG table records every LLM request, response, token usage and trace | 03, 03b, 09 |
| R12.7 | Examine an individual result and determine prompt version and model that produced it | 03, 03b |
| R13 | End-to-end check: TOC-at-back book with batch indexing; find cover; read while pending; compare with second title in strict mode; follow a citation per author; reopen after container recreation; same links show highlighted passages | 22 |
