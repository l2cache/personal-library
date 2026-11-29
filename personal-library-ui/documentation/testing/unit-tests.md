# Unit tests (Vitest)

`npm test` runs `src/**/*.test.{ts,tsx}` in jsdom (`vite.config.ts`, setup in `src/test/setup.ts`); `pl.ps1 ui` runs the
type check, lint, the generated-API check and the tests. The API is mocked with the MSW handlers of `src/test/handlers.ts`
and the server of `src/test/server.ts`; a request without a handler fails the test.

## Run time and load

- Every test file runs in its own isolated worker with a jsdom of its own (`isolate` stays on: the files share no state
  only because of that). `maxWorkers` in `vite.config.ts` bounds the pool. Reason: with one worker per logical CPU (23 on the
  development machine) the files starve each other, and with a Gradle build beside them a test that takes 1.3 s alone took over
  5 s and hit the 5 s test timeout; a pool of a few workers takes the same wall time for the whole run (importing and
  setting up the environment per file dominates it) and keeps each test near its time alone.
- A test that looks at polling or another interval (`ProcessingPanel.test.tsx`) uses fake time that also follows the real
  clock (`vi.useFakeTimers({ shouldAdvanceTime: true })`) and moves it with `vi.advanceTimersByTimeAsync` inside `act`;
  it MUST NOT wait for an interval in real time. Reason: a real 2 s interval plus a 2.5 s wait leaves 0.5 s of the 5 s
  timeout and turns any slow moment into a failure.
- `userEvent.setup()` keeps the library's default pause between events: tests such as `CategoryTree` and `BookPage` depend
  on it to let a render settle between two clicks.
- A raised timeout belongs on a single test with a comment saying what takes the time, never in the config.

## Rules

- No fixed waits and no assertions on generated class names (`.claude/rules/ui.md`).
- A test that asserts on what must not happen (no second request) moves fake time past the interval first, so that the
  assertion can fail.
