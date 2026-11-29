---
paths:
  - "personal-library-service/src/test/**"
---

## Service tests: independence and time

The binding rules (one container per JVM, forks, library reset, `startup-enqueue` off, `FreshDatabase`, stripped API
keys, waiting on events) are in `personal-library-service/documentation/build/build-and-run.md`, section "Integration
tests": read it before writing or changing a test. What review and red full runs added on top:

- A test passes alone and in the full `check`. Within a fork every class of the JVM shares one database and the stub
  vendor's global switches: never rely on rows, tags, titles or settings another class created, and never use a fixed
  name another test also uses (a shared tag "zymurgy" made two steps flaky). Generate unique names.
- Data a test needs across its own methods is seeded in its own `@BeforeAll` (the class starts with an empty library;
  `AbstractPipelineIT` and `AbstractClassifyIT` empty it before every test).
- No fixed port, no fixed file, no state outside the database or the JVM: the forks run at the same time.
- No tight wall-clock bound ("under 900 ms" failed in a full run); measure the property (ordering, a counter, a latch).
  No `Thread.sleep` to wait for a state.
- An assertion must be able to fail: after writing a test for a fix, check that it fails against the old behavior.
- PDFs come from `TestPdfFactory`, never committed binaries; no live API key (stub vendor or `MockVendorServer`).
- A new or changed test runs three times on its own (`pl.ps1 tests -Tests "*SomeIT" -Repeat 3`, which adds
  `cleanTest` and `--no-build-cache`) and once inside the full `pl.ps1 check`.
- Property and fuzz tests print their seed on failure.
