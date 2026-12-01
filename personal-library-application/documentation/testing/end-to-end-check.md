# The requirements end-to-end check

The example check of the requirements, automated: upload a book whose contents are at the back with batch indexing, find
its cover, read it while indexing is pending, compare it with a second title in strict library mode, follow one citation
per author, recreate the containers with an empty cache, and open the conversation and the same links again.

## Code locations

- `personal-library-service/src/test/java/com/personallibrary/SamplePdfs.java` and the Gradle task `generateSamplePdfs`
  (`.\gradlew.bat generateSamplePdfs [-PsamplesDir=<dir>]`, default `../../personal-library-data/samples`): two synthetic
  books on service boundaries, by different authors.
  - `boundaries-by-responsibility.pdf` ("Service Boundaries by Responsibility", Maren Okafor): contents on the last page, two
    front pages numbered i and ii, so the printed page n is PDF page n + 2.
  - `boundaries-by-change.pdf` ("Service Boundaries by Change", Tomas Lindqvist): contents on the third page, three front
    pages, so the printed page n is PDF page n + 3.
- `personal-library-ui/e2e/requirements-e2e.spec.ts`: the Playwright spec, `PL_E2E_PHASE` 1 or 2 selects the phase (a phase
  that is not selected is skipped). It belongs to the Playwright project `requirements`, which exists only when
  `PL_E2E_SCENARIO=requirements`; the project `specs` ignores the file.
- `scripts/e2e.ps1 -Scenario requirements [-Live] [-TimeoutMinutes n]`: the orchestration (below).
- `scripts/check-doc-links.ps1`: the link check of the documentation (below).

## The scenario (stub)

```powershell
cd personal-library-application
.\scripts\e2e.ps1 -Scenario requirements [-Instance <name>]
```

1. Wipes the e2e data directory (as every `e2e.ps1` run does), rewrites the sample books with `generateSamplePdfs` into
   `samples` next to the e2e data directory (`personal-library-data/e2e-instances/<name>/samples` with `-Instance`, removed
   with the instance; `personal-library-data/samples` for the shared stack), so parallel runs and worktrees never share
   books. It starts the stub stack with a stub batch latency of 40 s (`PL_E2E_BATCH_LATENCY`), long enough to see the pending
   state on a slow machine.
2. **Phase 1** (`--project=requirements`, `PL_E2E_PHASE=1`): uploads book A with title, author and **batch** indexing; finds
   its card (title, author, cover image loaded) with the badge "Catalogued · indexing pending (batch)"; opens it in the
   reader from the card while the badge says so; checks the contents at the back on the book page (printed page 4 is PDF page
   6); waits for "Ready for questions"; uploads book B (synchronous, contents at the front); starts a conversation over the
   selected books A and B, strict library (the radio is checked), intent "Compare authors"; asserts a comparison with one
   column per author; for each author opens the first evidence citation of that author's panel and checks the reader: the
   page rendered, highlight rectangles visible, the line "p. N · PDF M" with M - N equal to the book's offset, the marker
   "Marked on PDF". Saves the conversation path, the two reader paths (with the citation ids), the printed and PDF pages, the
   number of highlight rectangles and the SHA-256 of the uploaded file A to `personal-library-ui/e2e/.state/<project>.json` (`PL_E2E_STATE`, one file per stack)
   (git-ignored).
3. **Recreation** (in `e2e.ps1`, between the two Playwright runs): `docker compose -p <project> down` (containers removed,
   the data directory kept), `docker volume rm <project>_pl-cache` (the disposable cache), `up -d --wait`. The project is
   `pl-e2e`, or `pl-e2e-<name>` with `-Instance`.
4. **Phase 2** (`PL_E2E_PHASE=2`): opens the saved conversation path (question, comparison with both authors, the same
   evidence links); opens both saved citation paths and requires the same pages, the same printed and PDF numbers and the same
   number of highlight rectangles; checks that the database directory of the stack exists on the host; downloads book A
   (`/api/books/{id}/file?download=true`) and compares its SHA-256 with that of the uploaded file.

The Playwright HTML reports are archived under `personal-library-ui/playwright-report/<project>/requirements-phase1` and
`requirements-phase2`, the traces under `test-results/<project>` (all git-ignored; `<project>` is `pl-e2e` or
`pl-e2e-<name>`). A failure in phase 1 stops the scenario before the recreation.

`recreate.ps1 -E2e -WipeCache` and the spec `e2e/recreation/citation-link.spec.ts` are a separate, shorter check of the same
durability; see [../compose/recreation.md](../compose/recreation.md).

## The live variant

```powershell
.\scripts\e2e.ps1 -Scenario requirements -Live [-TimeoutMinutes 180] [-Instance <name>]
```

For the owner's manual acceptance run; never part of the build and never run by a developer or reviewer. The same
spec runs with the model profile `default` (`PL_E2E_PROFILE`): generation (the contents of book A, summaries, the
comparison) through Anthropic, batch indexing of book A through the Anthropic Message Batches API, decisions through
TypeSafe, embeddings through Voyage. `PL_ANTHROPIC_API_KEY`, `PL_TYPESAFE_API_KEY` and `PL_VOYAGE_API_KEY` are loaded from the
user scope (`PL_OPENAI_API_KEY` is not needed: it is only for substitution and switching) and are never printed; the script
stops when one is missing. The batch is followed at the pace of the real service (`PL_E2E_BATCH_POLL`, `MINPOLL`, `MAXPOLL`).
`-TimeoutMinutes` (default 180) is the longest wait for one step that depends on a model: the batch of book A, the
readiness of book B, the answer. It costs money (two books of 13 and 13 pages, one comparison) and a real batch can take
hours; a timeout stops the run, the stack is removed as after any run. After a timeout the stack can be kept with
`-KeepRunning` and examined.

The live variant asks with Haiku (the spec picks `anthropic/claude-haiku-5-5` in the composer's model list, as the live
checks of the repository do; the fixed-model prompts keep their own models). Expectations differ only in what a stub
guarantees: the live comparison must still cite both authors (the spec asserts one column per author with the author's name
and a citation of each book) and the highlight must still be located. The stub run asserts that the strict comparison has
no unsupported claim; the live run does not fail on one, it reports the number of unsupported-claims blocks in the output
and as a Playwright annotation. Whether the answer reads well is for the owner to judge.

## The link check

```powershell
.\scripts\check-doc-links.ps1
```

Checks every relative link of the three `documentation` directories, `CLAUDE.md`, `README.md` and `.claude/rules/*.md`: the
file exists and a `#fragment` names a heading of it; links in code spans and fenced blocks are ignored. It also requires
every topic file of a part to be reachable from that part's `documentation/index.md` (through links of the files reached).
Exit code 1 with the list of problems otherwise.

## Rules

- The scenario MUST start from a wiped e2e data directory and MUST NOT use the real stack. Reason: it uploads books and
  recreates containers; `e2e.ps1` refuses any data directory not named `e2e`.
- Phase 2 MUST NOT upload or ask anything new; it uses only what phase 1 saved. Reason: it proves that links made before the
  recreation still work.
- A new requirement that has a user-visible path is added to this spec or to a spec of the project `specs`, and to
  [requirements-traceability.md](requirements-traceability.md). Reason: the table is the map of what proves what.
