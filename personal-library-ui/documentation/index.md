# Personal Library UI — documentation

Front-end of the personal library: TypeScript, React, Vite, Mantine. Project-wide commands are in the repository
`CLAUDE.md`.

| Topic | Read when |
|---|---|
| [build/toolchain.md](build/toolchain.md) | Installing or running the UI; Node version problems; scripts, generated API types, tests, Docker image, nginx |
| [features/upload.md](features/upload.md) | Changing the upload dialog, its optional details, rejection messages; how upload progress and problem responses are handled |
| [features/library-grid.md](features/library-grid.md) | Changing the library page: the cover grid, cards, `BookCover`, `ReadinessBadge` |
| [features/search.md](features/search.md) | Changing the library search bar, the filter drawer or the criteria in the address bar; the author browser |
| [features/organization.md](features/organization.md) | Changing favourites, reading status, the tag editor, book categories or the category tree editor and browse page |
| [features/collections.md](features/collections.md) | Changing the collections page (list, filter, routes), the add-to-collection menu, saving a search as a smart collection or the collection page |
| [features/book-page.md](features/book-page.md) | Changing the book page (`/books/:bookId`), the metadata form, or adding a section to the page from another feature |
| [features/summaries.md](features/summaries.md) | Changing the Summaries section of the book page (book summary, chapter groups, the states of the stage) or the reader's Summary panel |
| [features/reader.md](features/reader.md) | Changing the reader (`/books/:bookId/read`), pdf.js loading and Range streaming, the page indicator, outline, or the highlight overlay |
| [features/passage-search.md](features/passage-search.md) | Changing the search page (`/search`), the reusable `ScopePicker`, the scope resolution summary or the passage results |
| [features/conversations.md](features/conversations.md) | Changing the conversation list or view (`/conversations`), the composer and its settings, the answer stream (SSE), the answer text rendering or the Ask about these books selection |
| [features/comparison.md](features/comparison.md) | Changing the comparison view of a COMPARE answer: author columns, disagreement table, the per-author evidence panel |
| [features/discovery.md](features/discovery.md) | Changing the Discovery page (`/discovery`): the readiness line, "Find a starting point", "Trace connections", "Compare approaches", "Assess overlap", the result views, the "What should I read next?" button of a conversation |
| [features/graph.md](features/graph.md) | Changing the knowledge-graph screens: the library map (`/graph`), the reading order and concept map of a book, the concept neighbourhood, the book page's Knowledge graph section, the drawing library and its lazy loading, graph performance |
| [features/citations.md](features/citations.md) | Changing the citation chip and card: pages, excerpt, gaps in words, the reader link |
| [shared/readiness.md](shared/readiness.md) | Changing `ReadinessBadge`: what the badge says about a book, in which cases "Ready for questions" shows, and the embedding-space line |
| [features/book-processing.md](features/book-processing.md) | Changing the Processing panel on the book page, its polling, the readiness badge texts or the stage display names |
| [testing/unit-tests.md](testing/unit-tests.md) | Writing or running a Vitest test; the worker pool, fake time for polling, why a test timed out under load |
| [testing/e2e.md](testing/e2e.md) | Writing or running a Playwright spec; the e2e data conventions (unique data, specs that need an empty library) |
| [structure.md](structure.md) | Adding a screen, route, API call or test; deciding where a file belongs |
| [features/settings.md](features/settings.md) | Changing the owner's settings on the Settings page (the explanation language), the vendor switch per role or the embedding spaces panel |
| [features/system-llm-calls.md](features/system-llm-calls.md) | Changing the model call log screens, the models and prompt registry of the Settings page, or their filters |
