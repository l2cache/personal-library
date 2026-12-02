# This is the home for the personal-library application source code.

A personal library lets me ask questions about the books I own, see how different authors answer them, and open the
passage behind each claim.

## Directory structure

```
./personal-library-service - source code of the back-end part of personal library
./personal-library-ui - source code of the front-end part of personal library
./personal-library-application - source code of back-end + front-end wiring. e.g. Docker Compose or any other wiring.
```

## Documentation approach

During project development, do not store project-related information in memory. Store all important information in the
repository.

- Use `CLAUDE.md` to store information on common processes;
- Use the `.claude` directory to store rules, skills, hooks and agents. Exception: the step agents
  (`step-developer`, `step-reviewer`) and the lead's `settings.json` live in the project home
  `D:\projects\PERSONAL-LIBRARY\.claude`, because Claude Code reads agents and project settings from the directory
  the session starts in (and its parents), and the lead starts there; they call the hook scripts of this repository.
  This repository's `.claude/settings.json` serves sessions started in the repository;
- Use the `documentation` directory inside the corresponding part of the personal library:

```
./personal-library-service/documentation/index.md
./personal-library-ui/documentation/index.md
./personal-library-application/documentation/index.md
```

## Common processes

All commands are PowerShell 7 (`pwsh`); the scripts in `personal-library-application/scripts` declare `#Requires -Version 7.0` and refuse to run
in Windows PowerShell 5.1. Prerequisites: Java 25, Docker with Compose, Node 26.13.1.

**Node 26 prefix.** The PATH default Node is 22; the UI requires Node 26.13.1 (`engine-strict`). Every shell session
that runs `npm` or `npx` starts with:

```powershell
$env:Path = "D:\development\tools\node\node-v26.13.1;$env:Path"; node -v   # must print v26.13.1
```

| Task | Command |
|---|---|
| Service build + all tests (needs Docker) | `cd personal-library-service; .\gradlew.bat check` |
| Only the large-file tests (200 MiB upload under a 256 MB heap; part of `check`) | `cd personal-library-service; .\gradlew.bat largeFileTest` |
| Export OpenAPI document for the UI | `cd personal-library-service; .\gradlew.bat test --tests "*OpenApiSpecExportTest"` |
| UI install, checks, tests (after the Node prefix) | `cd personal-library-ui; npm ci; npm run check; npm test` |
| Regenerate UI API types (after an API change; commit `src/api/schema.ts`) | `cd personal-library-ui; npm run api:generate` |
| Start the stack, wait for healthy, open `http://localhost:8080` | `cd personal-library-application; .\scripts\up.ps1` |
| Stop the stack (data is kept) | `cd personal-library-application; docker compose down` |
| Recreate containers, optionally with an empty cache | `cd personal-library-application; .\scripts\recreate.ps1 [-WipeCache]` |
| Recreate the isolated e2e stack with an empty cache (what the citation-link spec does; the instance from `e2e.ps1`) | `cd personal-library-application; .\scripts\recreate.ps1 -E2e [-Instance <name>] -WipeCache` |
| End-to-end specs against the isolated stub stack (Playwright needs `PL_BASE_URL`; it refuses 8080, and the recreation spec runs only under this script) | `cd personal-library-application; .\scripts\e2e.ps1 [-NodeHome <dir>] [-Instance <name>]` |
| The requirements end-to-end check: two sample books, upload with batch indexing, comparison, recreation with an empty cache, the same links again (stub; `-Live` is the owner's run with real keys) | `cd personal-library-application; .\scripts\e2e.ps1 -Scenario requirements [-Instance <name>] [-Live]` |
| Check the links and the index coverage of every `documentation/` | `cd personal-library-application; .\scripts\check-doc-links.ps1` |
| Import a folder tree of PDFs (one manual collection per top-level directory; resumable, manifest in the root; every upload costs model calls; always `-DryRun` first; never against a stack you did not mean to fill; see `operations/folder-import.md`) | `cd personal-library-application; .\scripts\import-folder.ps1 -Root D:\library\HumbleBundleIT -DryRun`, then without `-DryRun` |
| Tests of the import script (starts the isolated stub stack `pl-e2e-imp`, removes it afterwards) | `cd personal-library-application; .\scripts\import-folder.tests.ps1 [-Instance imp]` |
| Timing tests (passage search on 450,000 chunks, 6-9 minutes; scoped retrieval on 90,000 chunks, about 4 minutes; the OVERLAP candidate search on 240 and 2,000 books, about 7 minutes (`*OverlapCandidatesTimingIT`), and through the chunk index on 260 and 2,000 books (`*OverlapIndexTimingIT`); not part of `check`; narrow with `--tests "*ScopedSearchTimingIT"`) | `cd personal-library-service; .\gradlew.bat timingTest` |
| Retrieval evaluation (manual, the lead's run with real keys on an isolated copy of the database restored from a `pg_dump` taken inside the container and moved with `docker cp`, never piped; costs money; not part of `check`; start with `--dry-run`; a real run needs `--max-spend-usd`; forward slashes in `--out`; see `retrieval-evaluation.md`) | `cd personal-library-service; .\gradlew.bat retrievalEval --args="--jdbc-url jdbc:postgresql://localhost:55433/<copy> --out D:/eval/run1 --dry-run"`, then `... --max-spend-usd 150` |
| The evaluation harness's own tests (manual like `timingTest`, stub vendors, Docker; not part of `check`, which only compiles them) | `cd personal-library-service; .\gradlew.bat retrievalEvalTest` |
| Opt-in live model tests (real key loaded into the process, a few tokens; `BatchLiveTest` follows one real batch per vendor for `PL_LIVE_BATCH_WAIT_SECONDS`, default 240, then cancels it) | `cd personal-library-service; .\gradlew.bat liveTest` |
| Dev loop | `docker compose up -d postgres`, `.\gradlew.bat bootRun --args="--spring.profiles.active=local"`, `npm run dev` |

**Verification helper.** `pwsh -NoProfile -File .claude\skills\pl-verify\scripts\pl.ps1 <check|tests -Tests "*X"|ui|api|e2e -Instance <name>|cleanup -Instance <name>>`
runs one job in the foreground (Node 26 set, full log in `%TEMP%\pl-verify`) and prints a summary; see
`.claude/skills/pl-verify/SKILL.md`. Hook tests: `pwsh -NoProfile -File .claude\hooks\test-hooks.ps1`.

**Gradle caches.** `personal-library-service/gradle.properties` turns on the build cache and the configuration cache. A test task whose
inputs did not change is `UP-TO-DATE` or `FROM-CACHE` and does not run again, so a green `check` can mean "nothing changed". When a test
must really re-execute (flaky test, environment change, verification before delivery), use `.\gradlew.bat check --rerun-tasks` (everything)
or `.\gradlew.bat cleanTest test --tests "*SomeIT"` (one class). `liveTest` is never cached and never up to date.

**API keys.** `PL_ANTHROPIC_API_KEY`, `PL_OPENAI_API_KEY`, `PL_VOYAGE_API_KEY`, `PL_TYPESAFE_API_KEY` are Windows user-scope
variables and keep the same name inside the containers. A shell started before they were added does not have them;
`up.ps1` and `recreate.ps1` load missing ones with `[Environment]::GetEnvironmentVariable('PL_ANTHROPIC_API_KEY','User')`.
Never print or commit key values.

**Delivery process.** Steps are delivered one at a time directly on `master` (no worktrees, no step branches): one
developer, then one reviewer. The real stack (`up.ps1`, `recreate.ps1`, the owner's database) belongs to the lead, who
restarts it after each reviewed step. Developers and reviewers never touch it; they run `e2e.ps1 -Instance <name>`
(own ports and data directory) and tear down only what they started. Flyway files are `V<code>_<seq>__name.sql`; a
step's code is the highest applied code + 1 (111.1 is followed by `V112_1__...`).

**Live checks** (the lead, against the real stack after deploy) ask with Haiku, not Sonnet or Opus: each conversation
a live check creates carries `settings.model: {vendor: "anthropic", model: "claude-haiku-5-5"}`. Calls whose model is
fixed in their prompt file (claim check, routing, titles, pipeline stages) are not changed by this setting.

Details: `personal-library-service/documentation/index.md`, `personal-library-ui/documentation/index.md`,
`personal-library-application/documentation/index.md`.
