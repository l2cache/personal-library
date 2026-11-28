# Toolchain, scripts and image

How the UI is built, checked and packaged.

## Node 26 is required

The UI needs Node.js **26.13.1**. `package.json` declares `engines.node` as `>=26.13.1 <27`, `.npmrc` sets
`engine-strict=true`, and `.node-version` / `.nvmrc` contain `26.13.1`. Running `npm ci` or `npm install` with another
Node (for example the Node 22 that is first on the owner's PATH) fails with an `EBADENGINE` error instead of producing
confusing errors later.

On the owner's machine Node 26 is installed at `D:\development\tools\node\node-v26.13.1`. Every PowerShell session that
runs `npm` or `npx` MUST start with:

```powershell
$env:Path = "D:\development\tools\node\node-v26.13.1;$env:Path"; node -v   # must print v26.13.1
```

`personal-library-application/scripts/e2e.ps1` prepends the Node directory itself (parameter `-NodeHome`, default from
`PL_NODE_HOME`, then the path above) and refuses to run with another version.

## Versions and the TypeScript decision

React 19.3.1, Vite 8.4.0, Mantine 9.8.2, React Router 8.5.3 (declarative mode, package `react-router`), TanStack Query
5.108.4, Vitest 5.1.2, Testing Library, MSW 3.0.8, Playwright 1.65.1, ESLint 10.16.0, typescript-eslint 8.74.0. All
versions are pinned exactly in `package.json`.

**TypeScript is 6.0.3, not 7.0.2.** typescript-eslint 8.74.0 declares the peer range `typescript >=4.8.4 <6.1.0`, so it
rejects TypeScript 7. Moving to TypeScript 7 requires a typescript-eslint release that supports it.

`openapi-typescript` 7.13.0 declares the peer range `typescript ^5.x`. `package.json` therefore has an `overrides`
entry that makes it use the project TypeScript (`$typescript`); generation works with 6.0.3. If this ever breaks, nest a
TypeScript 5.9 copy for `openapi-typescript` through the same `overrides` entry.

## Scripts

| Script | Does |
|---|---|
| `npm run dev` | Vite dev server on `localhost:5173`; `/api` and `/v3` are proxied to the service on `localhost:8081` |
| `npm run build` | `tsc --noEmit`, then `vite build` into `dist/` |
| `npm run check` | `typecheck` (`tsc --noEmit`) + `lint` (ESLint) + `api:check` |
| `npm test` | Vitest (`src/**/*.test.{ts,tsx}`, jsdom, MSW) |
| `npm run api:generate` | Regenerates `src/api/schema.ts` from `../personal-library-service/build/openapi.json` |
| `npm run api:check` | Fails when `src/api/schema.ts` differs from what the OpenAPI document generates (`scripts/api-check.mjs`) |
| `npm run e2e` | Playwright specs in `e2e/` against `PL_BASE_URL` (default `http://localhost:8080`) |

`build/openapi.json` is produced by the service test `OpenApiSpecExportTest`
(`.\gradlew.bat test --tests "*OpenApiSpecExportTest"` in the service directory). When the service API changes, run
that test, then `npm run api:generate`, and commit `src/api/schema.ts`.

## Unit tests

`src/test/setup.ts` starts an MSW server (`src/test/server.ts`) for every test file and fails on requests without a
handler; it also supplies the `matchMedia` and `ResizeObserver` stubs Mantine needs in jsdom. Handlers are in
`src/test/handlers.ts` and take their payload types from `src/api/schema.ts`. Tests render `<App />` inside a
`MemoryRouter`.

## Playwright

`playwright.config.ts` reads the base URL from `PL_BASE_URL`. Specs run against the compose end-to-end stack through
`personal-library-application/scripts/e2e.ps1`; see the application documentation. The first run installs Chromium
(`npx playwright install chromium`, done by the script).

## Docker image

`Dockerfile`: `node:26.13.1-alpine` runs `npm ci` and `npm run build`; `nginx:1.30.8-alpine` serves `dist/`. The build
context contains only what the build needs (see `.dockerignore`), so `src/api/schema.ts` MUST be committed.
`nginx.conf`:

- SPA fallback to `index.html`;
- `/api/` and `/v3/` proxied to `service:8081` with `proxy_buffering off` (streamed responses), `proxy_request_buffering
  off` for `/api/`, and the same `Host` / `X-Forwarded-*` headers for both;
- the upstream is resolved per request through Docker's resolver (`127.0.0.11`, variable `proxy_pass`), so recreating
  only the service container does not leave nginx with a stale IP;
- `client_max_body_size 210m` (the upload limit is 200 MiB plus form overhead);
- built `/assets/*.mjs` files are served as `text/javascript` (the pdf.js worker); `/pdfjs/` holds the pdf.js support
  files the build copies from `pdfjs-dist` (see [../features/reader.md](../features/reader.md)).