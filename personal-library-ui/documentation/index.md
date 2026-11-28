# Personal Library UI — documentation

Front-end of the personal library: TypeScript, React, Vite, Mantine. Project-wide commands are in the repository
`CLAUDE.md`.

| Topic | Read when |
|---|---|
| [build/toolchain.md](build/toolchain.md) | Installing or running the UI; Node version problems; scripts, generated API types, tests, Docker image, nginx |
| [features/upload.md](features/upload.md) | Changing the upload dialog, rejection messages or the book list; how upload progress and problem responses are handled |
| [features/reader.md](features/reader.md) | Changing the reader (`/books/:bookId/read`), pdf.js loading and Range streaming, the page indicator, outline, or the highlight overlay |
| [testing/e2e.md](testing/e2e.md) | Writing or running a Playwright spec; the e2e data conventions (unique data, specs that need an empty library) |
| [structure.md](structure.md) | Adding a screen, route, API call or test; deciding where a file belongs |
| [features/system-llm-calls.md](features/system-llm-calls.md) | Changing the model call log screens, the Settings page (models, test call, prompt registry) or their filters |
