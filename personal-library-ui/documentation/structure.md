# Structure

Where code lives in `personal-library-ui/src` and how the pieces connect.

```
src/
  main.tsx            mounts <App /> inside BrowserRouter, imports Mantine styles
  app/                App.tsx (providers), theme.ts (Mantine theme: popovers are positioned `fixed`), routes.tsx (aggregates the features), Shell.tsx (layout), NotFoundPage.tsx
  api/                schema.ts (generated, committed), client.ts (typed fetch helpers)
  features/<area>/    one folder per feature: pages, components, query hooks
  test/               Vitest setup, MSW server and handlers
e2e/                  Playwright specs (conventions: testing/e2e.md)
scripts/              api-check.mjs
```

## Flow

`App` creates the TanStack `QueryClient` (retries disabled), the Mantine provider (colour scheme follows the OS) and
the routes. Every route is rendered inside `Shell`: a Mantine `AppShell` with the sidebar and a footer.

- Routes: each feature exports a `Feature` (routes and nav items) from `features/<area>/routes.tsx`; `app/routes.tsx`
  lists them. `/` is the library (`features/library/LibraryPage.tsx`), `/books/:bookId/read?page=N` is the reader
  (`features/reader/routes.tsx`, see [features/reader.md](features/reader.md)), `/search` is "Search inside books" (`features/search/routes.tsx`, see [features/passage-search.md](features/passage-search.md)), `/conversations` and `/conversations/:conversationId` (also `/conversations/new`) are the conversations (`features/conversations/routes.tsx`, see [features/conversations.md](features/conversations.md) and [features/citations.md](features/citations.md)), `/system/llm-calls` and `/settings`
  are described in [features/system-llm-calls.md](features/system-llm-calls.md); any other path renders
  `NotFoundPage`. The app opens
  directly into the library; there is no sign-in.
- The library page (`features/library`, see [features/library-grid.md](features/library-grid.md)) has an "Add book"
  button (`features/upload`, see [features/upload.md](features/upload.md)), the empty state "No books yet" and a grid of
  covers. `/books/:bookId` is the book page (`features/book`, see [features/book-page.md](features/book-page.md)).
- The sidebar links to Library, Authors and Categories (nav items with `placement: 'sidebar'`; see
  [features/search.md](features/search.md), [features/organization.md](features/organization.md)); Conversations links to `/conversations`; Discovery links to `/discovery`
  ([features/discovery.md](features/discovery.md)); Library map links to `/graph` ([features/graph.md](features/graph.md), whose screens are lazy chunks). Below them the shell renders the collections section
  ([features/collections.md](features/collections.md)).
- The footer also links the `placement: 'footer'` items (Model calls, Settings). `features/system/SystemFooter.tsx`
  shows application name and version, PostgreSQL and pgvector versions
  and the model profile from `GET /api/system/info` (`data-testid="system-info"`), or "Service unavailable".

## API access

- `src/api/schema.ts` is generated; never edit it by hand (see the toolchain topic).
- `src/api/client.ts` exposes `api.<call>()` functions that use `fetch` (uploads use `XMLHttpRequest` for progress) with
  relative URLs (`/api/...`) and return types from `schema.ts`.
- The answer stream is the one API call that does not go through `api`: `features/conversations/askStream.ts` reads
  the `text/event-stream` response of `POST /api/conversations/{id}/messages` with `fetch` and a `ReadableStream`
  (see [features/conversations.md](features/conversations.md)).
- Components read server state through TanStack Query hooks in the feature folder (for example `useSystemInfo`,
  `useBooks`). A non-2xx response throws `ApiProblem` (status, `code`, detail).

## How to add a screen

1. Add the folder `features/<area>/` with the page component and its query hooks.
2. Add `features/<area>/routes.tsx` exporting a `Feature` with its routes and nav items, and add it to the list in
   `app/routes.tsx`.
3. Add `api` functions in `api/client.ts`, using the generated types.
4. Add a Vitest test that renders `<App />` in a `MemoryRouter` with MSW handlers (`test/handlers.ts`), and a
   Playwright spec when the screen is part of an end-to-end flow.