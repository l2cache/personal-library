---
name: pl-verify
description: Run Personal Library verification (full service check, single test classes, UI checks, isolated e2e, OpenAPI export plus schema.ts, e2e cleanup) with one command that prints a compact summary instead of the whole log. Use for every Gradle, npm or e2e verification run in this repository.
argument-hint: "check | tests -Tests <pattern> [-Repeat 3] | ui | api | e2e -Instance <name> | cleanup -Instance <name> | summary"
---

One script, run in the foreground with the tool timeout set to 600000 ms:

`pwsh -NoProfile -File "${CLAUDE_SKILL_DIR}/scripts/pl.ps1" <command> ...`

(absolute path: `D:\projects\PERSONAL-LIBRARY\personal-library\.claude\skills\pl-verify\scripts\pl.ps1`)

| Need | Command | Time |
|---|---|---|
| Definition-of-done service run: `check --rerun-tasks` (`test` in two forks, then `largeFileTest`) | `pl.ps1 check` (`-Forks 1` for the serial run) | about 3 min |
| Really re-run test classes (`cleanTest test --tests ... --no-build-cache`), optionally several times | `pl.ps1 tests -Tests "*ScopeResolverIT" -Repeat 3`; `@Tag("large")` classes: add `-Task largeFileTest`; the retrieval-evaluation harness tests: `-Task retrievalEvalTest`. The summary counts only the result directory of the task that ran | seconds to 1 min per run |
| UI with Node 26.13.1: `npm ci`, `npm run check`, `npm test` | `pl.ps1 ui` (`-NoInstall` skips `npm ci` while iterating) | 1-2 min |
| OpenAPI export, `npm run api:generate`, diff stat of `src/api/schema.ts` | `pl.ps1 api` | about 1 min |
| Isolated e2e stack, Playwright specs, teardown, then the instance data directory is removed | `pl.ps1 e2e -Instance s16` (`-Keep` keeps the data directory) | 3-5 min with image builds |
| Remove containers, volumes, networks and `e2e-instances\<name>` of one instance | `pl.ps1 cleanup -Instance s16` | seconds |
| Print the last summary again | `pl.ps1 summary [-Of check]` | |

- Output: a `RESULT <command> exit=<n> duration=<s> log=<path>` line, test counts of this run only, the failed tests
  with their messages and, for a failed build, the "What went wrong" lines. The full log stays in
  `%TEMP%\pl-verify\<command>.log`; open it with offset/limit or `Select-String`, never whole.
- Instance names: developer `s<NN>`, reviewer `r<NN>`. The script only touches compose project `pl-e2e-<name>` and
  `personal-library-data\e2e-instances\<name>`; it never starts, stops or writes to the real stack.
- One job at a time: the jobs share the Gradle build directory and the test result XML.
