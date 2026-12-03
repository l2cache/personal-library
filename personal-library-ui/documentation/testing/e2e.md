# End-to-end specs

Playwright specs in `e2e/`, run against the isolated stub stack with `personal-library-application/scripts/e2e.ps1`
(command in the repository `CLAUDE.md`). The script wipes the e2e database before every run. Several checkouts can run
it at the same time through instances (`-Instance`, own ports, containers and data directory); see
[the application's parallel e2e topic](../../../personal-library-application/documentation/testing/parallel-e2e.md).

## Code locations

- `playwright.config.ts` - projects, base URL (`PL_BASE_URL`, **required**: the config throws without it and for a URL on
  port 8080, the real stack), one worker. The `recreation` project exists only when `PL_E2E_SCRIPT=1`, which `e2e.ps1` exports.
- `e2e/fresh-database/` - specs that need an empty library.
- `e2e/books.ts` - `unique(prefix)` and `uploadIndexedBook(page, title, pdf?)`: uploads a generated PDF (default: the
  23-page book of `tocPdf.ts`, two roman front pages, so the printed page is the PDF page minus two) and waits until it
  is ready for questions; `ask.spec.ts` and `passage-search.spec.ts` use it.
- `e2e/requirements-e2e.spec.ts` - the requirements end-to-end check in two phases (`PL_E2E_PHASE`), the Playwright project
  `requirements`, which exists only when `PL_E2E_SCENARIO=requirements` and which the project `specs` ignores. It reads the two
  sample books written by `gradlew generateSamplePdfs` (`PL_SAMPLES_DIR`), keeps the links between the phases in
  `e2e/.state/<project>.json` (`PL_E2E_STATE`, git-ignored, one file per stack) and writes its reports to
  `playwright-report/<project>/requirements-phase1` and `-phase2` (`PL_REPORT_DIR`) and its traces to
  `test-results/<project>` (`PL_E2E_OUTPUT_DIR`), so two instances run from one checkout do not overwrite each other. The script, the recreation between the phases and the live variant:
  [the application's end-to-end check](../../../personal-library-application/documentation/testing/end-to-end-check.md).
- `e2e/recreation/` - specs that restart the stack; the Playwright project `recreation` depends on `specs` and runs last.
  `recreation/citation-link.spec.ts` calls `scripts/recreate.ps1 -E2e [-Instance <name>] -WipeCache` (the instance comes from
  `PL_E2E_INSTANCE`, which `e2e.ps1` sets) and proves that a citation link marks its passage again. The spec also skips itself unless `PL_E2E_SCRIPT=1`, so a hand-run
  `npx playwright test` against some stack never restarts containers.
- `e2e/popover-page-end.spec.ts` - the Collections popover of the last book at the end of a long page (small window): per
  frame, the document height and the dropdown position stay stable and the dropdown does not lengthen the page.
- `e2e/*.spec.ts` - all other specs; `e2e/testPdf.ts` - generated PDFs (pages with text, `/PageLabels`, `/Rotate`, large
  padded files written without holding them in memory).

## Convention

- The specs share one stack and one library and run one after another, so a spec MUST NOT depend on the order of file
  names or on what other specs left behind. Reason: any new spec would otherwise break an unrelated one.
- Every spec creates its own uniquely named data (a book with a name containing a timestamp and random suffix) and
  asserts only on its own rows (find the row or book by that name); it MUST NOT assert on counts or on emptiness of
  shared lists.
- A check that needs an empty library goes into `e2e/fresh-database/`. That folder is the Playwright project
  `fresh-database`, and the `specs` project (everything else) declares it in `dependencies`, so it runs first, before
  any other spec uploads a book, and the other specs are skipped when it fails. Reason: emptiness is guaranteed by the
  freshly wiped database plus this ordering, not by file names.
- Running `npx playwright test` against a stack that already holds books (for example after `e2e.ps1 -KeepRunning`)
  fails the `fresh-database` project; use `--project=specs --no-deps` for such manual runs.
- Specs MUST NOT assume which instance they run in (ports and data directory differ per instance); they use only
  `baseURL`, which `e2e.ps1` sets.
- `batch-indexing.spec.ts` relies on the e2e overlay's stub batch settings (`compose.e2e.yaml`: a stub batch stays in progress for
  12 s, polled every second), which make the pending state visible for a few seconds.
- `ask.spec.ts` asks in the stub profile, whose answers are deterministic ("According to <title>, <first sentence> [P1].");
  it checks the citation card for both page numbers and the reader link. The stream passes through nginx, which must not
  buffer `/api/` and must wait long between events (`proxy_buffering off`, 600 s timeouts in `nginx.conf`).
- `citation-highlight.spec.ts` measures the highlight: every rectangle must lie on the page and cover text that pdf.js drew in
  the text layer (`askAboutBook` in `books.ts` asks through the UI and returns the first citation).
- Specs MUST NOT need a live API key (the stack uses the `stub` model profile).

## Measuring rather than assuming

Specs that prove a property of the browser, not just the presence of an element, measure it: the text layer geometry
is compared with the glyphs read from the canvas, and the large-book streaming spec sums the bytes that really arrive
(Chrome DevTools protocol `Network.dataReceived`). See [../features/reader.md](../features/reader.md).
