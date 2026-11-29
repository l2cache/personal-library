---
paths:
  - "personal-library-ui/src/**"
  - "personal-library-ui/e2e/**"
---

## UI code

Each rule below was a review finding in Steps 05, 07, 09, 12 or 13.

- Match by identity, never by position: a citation chip, a section, a collection or a row is found by its id or label;
  when the labels disagree, render plain text, not the neighbouring item's data.
- Every effect that opens a resource (pdf.js loading task, worker, EventSource, listener) cleans it up, including when
  the cleanup runs before an async import resolves.
- Background status changes (`AWAITING_BATCH`, processing stages) refresh the views that show them; a view never goes
  stale while a book is in a non-final state.
- Inputs do not trigger navigation or requests on every keystroke; commit on Enter or blur.
- `src/api/schema.ts` is generated: never edit it by hand; after an API change run `pl.ps1 api` and commit it.
- Unit tests mock the API with the MSW handlers in `src/test/handlers.ts`; no fixed waits (use `findBy*`/`waitFor` or
  fake timers); do not assert on generated class names.
- Playwright specs run only through `scripts\e2e.ps1 -Instance <name>` (`pl.ps1 e2e`): the config refuses to start
  without `PL_BASE_URL` and refuses port 8080.
- No half-wired UI: an unfinished feature is absent, not disabled.
