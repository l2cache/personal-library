---
paths:
  - "personal-library-service/src/main/**"
---

## Service main code: failure semantics

Each rule below was a review finding in Steps 02-15.

- No silent fallback. A `catch` that returns a default, an empty list or a "not found" state is a deliberate,
  documented decision; a failure the caller needs to know about surfaces as a typed error or an explicit state
  (`FAILED` vs `NOT_FOUND`), and a transient failure is never stored as a permanent verdict.
- Read paths never answer 500 because of stored data. Every GET and list endpoint copes with an unreadable or old JSON
  column (tolerant reader), a missing row, user text with special characters and a library of thousands of books. One
  bad row does not break a whole list and stays deletable.
- Bound everything that comes from outside or grows with the library: request and response sizes, number of pages,
  the input sent to a model, streamed bodies, list endpoints (summary columns, paging).
- Concurrency: guard an `UPDATE` with the state it expects (`WHERE id = ? AND status = ?`) and handle zero rows; a
  lease or fence covers the stage's own writes; duplicate requests (double upload, two workers) end in 409 or one winner.
- Transactions: a log or audit row written on the failure path survives the rollback of the caller's transaction; no
  first-use side effect (prompt revision, registry entry) inside a caller's transaction.
- Offsets and coordinates state their unit and origin (characters vs code points, 0- vs 1-based, printed vs PDF page,
  fractions of the crop box) in the type or a one-line comment, and are checked at the boundary.
- Javadoc and comments describe what is implemented: no "will", "later step", step numbers.
- A Flyway migration that is on `master` is never edited, renamed or removed; a change is a new migration.
