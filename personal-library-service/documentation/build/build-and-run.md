# Build and run

How to build, test and run `personal-library-service`, and what the build is made of.

## Code locations

- `build.gradle.kts`, `gradle/libs.versions.toml` - build definition; versions of Spring Boot, Spring AI, Spring
  Modulith, springdoc and Testcontainers live only in the catalog.
- `src/main/resources/application*.yml` - configuration and profiles.
- `src/main/resources/db/migration/` - Flyway SQL migrations (`V<n>__<name>.sql`; from the model layer on the version is `V<code>_<seq>`, where the code is the highest applied code + 1, for example `V111_1__sections.sql`).
- `Dockerfile` - image of the service.
- `src/test/java/com/personallibrary/AbstractIntegrationTest.java` - base class of integration tests.

## Toolchain and dependencies

- Gradle wrapper, Kotlin DSL, Java toolchain 25. Run `.\gradlew.bat` from the service directory.
- Spring Boot with the Boot BOM; Spring Modulith, springdoc-openapi and Testcontainers are pinned in the catalog.
- Spring AI 2.1 is used through `spring-ai-anthropic` and `spring-ai-openai` only (no starters; auto-configuration is disabled with `spring.ai.model.*: none`). JMustache renders prompts, snakeyaml-engine (YAML 1.2) parses their frontmatter and networknt json-schema-validator checks structured answers.
- Flyway comes from the Boot BOM; the PostgreSQL module `flyway-database-postgresql` is required for PostgreSQL 18.
- Persistence is Spring Data JDBC for aggregates and `JdbcClient` for read models and other hand-written SQL; there is
  no JPA. Aggregate conventions: [../architecture/aggregates.md](../architecture/aggregates.md).
- Apache PDFBox 3.0.8 opens uploaded PDFs; the PostgreSQL JDBC driver is an `implementation` dependency because the
  large-object API is used directly.
- `jar` is disabled; `bootJar` writes `build/libs/app.jar`.

## Commands

| Task | Command |
|---|---|
| Build and run all tests, including `largeFileTest` (not `timingTest`) | `.\gradlew.bat check` |
| Only the large-file tests (256 MB heap) | `.\gradlew.bat largeFileTest` |
| Passage-search timing on 450,000 chunks (6-9 minutes, on demand) | `.\gradlew.bat timingTest` |
| Everything except the large-file, live and timing tests (two forks, about 2.5 minutes) | `.\gradlew.bat test`; one fork (about 3.5 minutes): `.\gradlew.bat test -PtestForks=1` |
| Really run again, whatever Gradle cached (`check` alone can be `UP-TO-DATE` or `FROM-CACHE`) | `.\gradlew.bat check --rerun-tasks`; one class: `.\gradlew.bat cleanTest test --tests "*SomeIT"` |
| Opt-in live vendor tests (real API keys, a few tokens) | `.\gradlew.bat liveTest` |
| Only the OpenAPI export | `.\gradlew.bat test --tests "*OpenApiSpecExportTest"` |
| Run against the compose database | `docker compose up -d postgres` (in `personal-library-application`), then `.\gradlew.bat bootRun --args="--spring.profiles.active=local"` |

The OpenAPI document is written to `build/openapi.json` by `OpenApiSpecExportTest`; the UI generates its types from it
(see the UI documentation).

## Configuration

| Property / variable | Default | Meaning |
|---|---|---|
| `PL_DB_URL`, `PL_DB_USER`, `PL_DB_PASSWORD` | `jdbc:postgresql://localhost:55432/personal_library`, `personal_library`, `personal_library` | Datasource; the defaults match the compose Postgres published on `127.0.0.1:55432` |
| `server.port` | `8081` | HTTP port inside the container and on the host |
| `personal-library.upload.max-bytes`, `.max-pages` | `209715200`, `2000` | Inclusive upload limits, see [../catalog/upload-eligibility.md](../catalog/upload-eligibility.md) |
| `personal-library.cache.directory` (`PL_CACHE_DIR`), `.max-bytes` (`PL_CACHE_MAX_BYTES`) | temp dir, 10 GiB | Disposable cache, see [../storage/cache.md](../storage/cache.md) |
| `spring.datasource.hikari.keepalive-time`, `.max-lifetime` | `30000` ms, `1500000` ms (25 min) | An idle pooled connection is probed every 30 s and retired after 25 min: the Docker network drops idle connections without telling either side, and the first use then fails with SQLSTATE 08006 (`An I/O error occurred while sending to the backend`); the pool size is `SPRING_DATASOURCE_HIKARI_MAXIMUM_POOL_SIZE` (`PL_DB_POOL_SIZE`) |
| `spring.servlet.multipart.*` | 256 MB file and request, 64 KB spool threshold | Uploads are spooled to disk |
| `personal-library.prompts.directory` (`PL_PROMPTS_DIR`) | empty (classpath only) | Directory read before the classpath prompts, see [../model/prompts.md](../model/prompts.md) |
| `personal-library.vendors.anthropic.api-key`, `.openai.api-key`, `.typesafe.api-key` (`PL_ANTHROPIC_API_KEY`, `PL_OPENAI_API_KEY`, `PL_TYPESAFE_API_KEY`) | empty | Vendor keys; absent means unavailable, never a startup failure |
| `personal-library.vendors.typesafe.base-url` | `https://api.typesafe.ai` | TypeSafe endpoint; tests point it at a local mock server (`personal-library.vendors.openai.base-url` does the same for OpenAI and must include `/v1`) |
| `personal-library.vendors.<vendor>.max-concurrency` | `4` | Background decision requests of one vendor in flight at the same time |
| `personal-library.decision.*` | see `application.yml` | Decision retry profiles (`background`, `interactive`: retries, attempt timeout, total deadline, backoff), `interactive-slots` and the per-vendor request budgets; see [../model/classification.md](../model/classification.md) |
| `personal-library.models.*` | see `application.yml` | Catalog, role switches, substitutions, `strict-vendors`, stub batch latency; see [../model/vendors-and-substitution.md](../model/vendors-and-substitution.md) |
| `personal-library.models.raw-capture.*` | `max-body=16MB`, `store-embedding-payloads=false` | Largest vendor response body or event stream kept in the call log (all roles) and whether embedding texts and vectors are stored verbatim; see [../model/llm-call-log.md](../model/llm-call-log.md) |
| `personal-library.model-profile` | `default` | Reported by `/api/system/info`; `application-stub.yml` sets it to `stub` |

Profiles:

- `local` - debug logging for `com.personallibrary`, for running the service on the host.
- `stub` - offline model profile. Integration tests always run with it; compose activates it when
  `PL_MODEL_PROFILE=stub` (compose passes `PL_MODEL_PROFILE` as `SPRING_PROFILES_ACTIVE`).

Actuator exposes `health` (with liveness/readiness probes) and `info`. The Docker health check calls
`/actuator/health/readiness`.

## Migrations

`V1__extensions.sql` creates the extensions `vector`, `lo`, `pg_trgm` and `unaccent`; `V2__pdf_blob.sql` the PDF
large-object table; `V3__book.sql` the book table; `V4__book_version.sql` its `version` column; `V030_1__model_layer.sql` the prompt revision and model call tables; `V030_2__model_layer_review.sql` the revision activation time and the call-log filter indexes. Flyway runs on startup. The
database user must be allowed to create these extensions (the compose Postgres user is a superuser).

## Integration tests

- MUST extend `AbstractIntegrationTest`. It starts one `pgvector/pgvector:0.8.7-pg18` container per JVM and wires it
  through `@ServiceConnection`; it activates the `stub` profile. Reason: one container keeps the suite fast and every
  test sees the real extensions.
- MUST NOT need an API key. Reason: tests run offline.
- Every differently configured test class adds a cached Spring context to the JVM, each with its own connection pool.
  The container runs with `max_connections=500` and the pool is capped at 8 connections per context; prefer sharing a
  base class and its properties (as `AbstractDecisionContractTest` does for the vendor mocks) over new property
  combinations. Wire-contract tests of the decision vendors run against `MockVendorServer` (a local HTTP server).
- Tests use `TestPdfFactory` for PDFs (never committed binaries); `AbstractIntegrationTest.CACHE_DIR` is the temporary
  cache directory of the context.
- A test that streams files at the size limits MUST be tagged `@Tag("large")` (see below). Reason: `test` excludes the
  tag so that the normal run stays fast and keeps a normal heap.
- Controller tests use `@AutoConfigureMockMvc` (package `org.springframework.boot.webmvc.test.autoconfigure`).
- Docker must be running for `check`.
- One Postgres container per test JVM, started once in the static initializer of `AbstractIntegrationTest` and never
  restarted between classes. It runs with `fsync`, `synchronous_commit` and `full_page_writes` off (a throw-away
  database; commits no longer wait for the disk, which made the seeding tests several times faster). A test that needs an
  empty, unmigrated schema (the migration tests) MUST take `FreshDatabase.create()`, a new database inside that container,
  and MUST NOT start a container of its own. Reason: a container start costs seconds and a second Postgres next to the first
  one is the thing the one-container rule exists to prevent.
- `test` runs its classes in `testForks` JVMs (`-PtestForks=<n>`, default 2; `1` is the serial run for a small machine or
  one readable log). Each fork is a test JVM with its own Postgres container (the static initializer above), its own
  temporary cache directory and so its own database: a fork never sees the books, tags or jobs of another. "One container
  per JVM, started once" stays true; `check` starts three containers (two forks, then `largeFileTest`). Reason: a
  container per JVM needs no coordination between JVMs. Nothing else is shared: servers bind port 0, temporary files and
  prompt directories are created per JVM, and `build/openapi.json` is written by one class only. A new test MUST keep it
  so (no fixed port, no fixed file, no state outside the database or the JVM). Gradle hands the classes to the forks
  without knowing their durations, so the forks end about 15 percent apart, and each pays about 10 s for its first
  application context. `largeFileTest` and `timingTest` stay single-fork.
- The library is shared by all classes of the JVM, so every class starts with it empty: `AbstractIntegrationTest` truncates
  `book` (with everything that hangs on it) before the class's own `@BeforeAll`, and `AbstractPipelineIT` and
  `AbstractClassifyIT` do it before every test. Reason: the job engine runs every due job of the database
  (`runUntilIdle()`) and the stub vendor's switches (`StubBatchControl`, `TocStubs.Controls`) are global to a context, so the
  books of an earlier test would be processed inside, and change the result of, the next one. A test that needs data across
  its own tests seeds it in its own `@BeforeAll`.
- `personal-library.processing.startup-enqueue=false` is set for every context (the startup pass of
  `ProcessingStarter` would queue the existing books again with every new context); `workers-enabled=false` and
  `models.batch.poller-enabled=false` leave the engine and the poller to the test. A test of the startup pass calls
  `ProcessingStarter.enqueueAll()` itself.
- Time: a test MUST NOT wait for a fixed time to see a state. It waits for the event (`Awaitility`, a latch, a counter
  that the injected fault increments) or drives the component itself (`runUntilIdle`, `pollDue`, `enqueueAll`).
  `StageFencingIT` is the only class that needs real time to pass (a 3 s lease, heartbeat every second); it checks the
  lease at the moment of a heartbeat count, not after a guess.
- Environment: the test tasks (`test`, `largeFileTest`, `timingTest`; not `liveTest`) remove `PL_ANTHROPIC_API_KEY`,
  `PL_VOYAGE_API_KEY`, `PL_OPENAI_API_KEY`, `PL_TYPESAFE_API_KEY`, `ANTHROPIC_API_KEY` and `OPENAI_API_KEY` from the test JVM,
  so the result does not depend on the shell and no test can reach a real vendor. A test that runs without the stub profile
  MUST set every vendor key it does not mock to empty (as `StrictVendorsIT` and `AbstractDecisionContractTest` do).

## Live tests

`liveTest` runs the classes tagged `live` (`GenerationLiveTest`, `IdentifyBookLiveTest`, which uploads a generated PDF and lets the real model identify it, `TypeSafeDecisionLiveTest`, `OpenAiDecisionLiveTest`) against the real vendors; it is not part of `check` and `test` excludes the tag. Each test is enabled only when its key variable is set in the process, so load one key from user scope for the run and never print it. The tests use prompts from a temporary directory and cost a few tokens each.

## Test output

Every `Test` task logs skipped and failed tests with the full exception, its causes and the stack trace, so a failure is
readable on the console without opening the report. `liveTest` and `timingTest` also list passed tests and show what the
tests print: that output is why they are run.

## Timing test

`timingTest` runs the classes tagged `timing` (`PassageSearchTimingIT`: 450,000 chunks and an HNSW build) in its own JVM. It is
not part of `check` and `test` excludes the tag; it is never cached or up to date, so it always executes when asked for.

## Large-file tests

`largeFileTest` (a `Test` task, part of `check`) runs the classes tagged `large` in a separate JVM with `maxHeapSize =
256m`; `test` excludes that tag. The task is declared `mustRunAfter(test)`: Gradle (configuration cache on) runs independent
tasks of one project at the same time, and without a hard ordering `largeFileTest` ran next to `test`, with a second
Postgres and a second Testcontainers resource reaper alive and both JVMs competing for CPU and disk. It has a Postgres of
its own (it is another JVM), started once.

`ExactLimitUploadIT` generates a PDF of exactly 200 MiB on disk, uploads it over real
HTTP as a streamed multipart body, downloads it again and compares SHA-256, and checks the +1 byte, 2000-page and
2001-page cases. It fails with an out-of-memory error if any step buffers a whole file.

## Docker image

Multi-stage: `eclipse-temurin:25-jdk` builds `bootJar` (tests are skipped there); `eclipse-temurin:25-jre` runs it as
the non-root user `app`. `curl` is installed in the runtime image for the health check, and `fontconfig`, `libfreetype6` and `fonts-dejavu-core`
because PDFBox renders the cover through Java AWT. The directory
`/var/cache/personal-library` is owned by `app` so a named volume mounted there is writable. The image sets `PL_CACHE_DIR` to that directory.