# Reader

The integrated PDF reader. Code in `src/features/reader`.

## Code locations

- `ReaderPage.tsx` - the route `/books/:bookId/read?page=N`: toolbar, outline sidebar, page view.
- `usePdf.ts` - opens the PDF with pdf.js; `pdfjs.ts` - the only module importing `pdfjs-dist` (worker setup, CSS);
  `pdfTypes.ts` - type re-exports and `NormalizedRect`.
- `PdfPageView.tsx` - one page: canvas, text layer, highlight overlay.
- `ReaderPageIndicator.tsx`, `pageLabel.ts` - the "p. xii · PDF 14" indicator and `?page=` parsing.
- `OutlineSidebar.tsx` - PDF outline tree and destination resolution.
- `HighlightOverlay.tsx` - highlight rectangles and `rectToPixels`.
- `useBookData.ts` - queries for the book and its page labels (`GET /api/books/{id}`, `GET /api/books/{id}/pages`).
- Tests: `ReaderPageIndicator.test.tsx`, `HighlightOverlay.test.tsx`, `ReaderPage.test.tsx` (deep link, outline, with
  `./pdfjs` mocked), Playwright `e2e/reader.spec.ts` (generated PDFs from `e2e/testPdf.ts`).

## Behaviour

- The library table has a "Read" link per book (`/books/{id}/read`). The reader shows one page at a time; the page
  number lives in the URL (`?page=N`, replaced on every move), so every page is a deep link. A missing, non-numeric or
  out-of-range `page` opens page 1.
- The toolbar has Previous/Next, a "Go to PDF page" input, the indicator, zoom (50 % to 300 %, steps in
  `ZOOM_STEPS`), an Outline toggle and a Download link (`/api/books/{id}/file?download=true`).
- Indicator: `p. <label> · PDF <n>` when the page has a printed label (`GET /api/books/{id}/pages`), `PDF <n>`
  otherwise, also while labels are loading or unavailable.
- `PdfPageView` exposes `data-testid="pdf-page"` with `data-page-number` and `data-rendered="true"` once canvas and
  text layer are done; the text layer is `data-testid="text-layer"`.
- Outline: items whose destination resolves to a page navigate to it; a PDF without outline shows "This PDF has no
  outline."

## Streaming

`usePdf` passes `url`, `disableAutoFetch: true` and `disableStream: true` to pdf.js. pdf.js then uses ranged XHR
requests (first 64 KiB, then the end of the file for the cross-reference table, then page chunks) and never
downloads the rest of the book. `disableStream` is required: with fetch streaming pdf.js starts an unranged request
and keeps receiving the whole file. `reader.spec.ts` proves it with a 150 MiB generated PDF by summing the bytes that
arrive for `/file` (Chrome DevTools protocol) and requiring a `206`. Server side:
[service file-streaming](../../../personal-library-service/documentation/catalog/file-streaming.md).

## Highlight overlay

`HighlightOverlay` takes rectangles normalised to the upright page (`x`, `y`, `width`, `height` as fractions 0..1,
origin top-left) plus the displayed size and the clockwise rotation. `rectToPixels` maps them to pixels for rotation 0,
90, 180 and 270; zoom needs no special handling because the display size already includes it. `PdfPageView` renders
the overlay when it is given `highlights`; `ReaderPage` passes none yet, only tests exercise it.

## Rules

- Code outside `pdfjs.ts` and `usePdf.ts`/`PdfPageView.tsx` MUST NOT import `pdfjs-dist` at run time (type imports are
  fine), and those two reach it by dynamic `import('./pdfjs')`. Reason: the library screens stay light and jsdom
  tests (which cannot load pdf.js) mock `./pdfjs` with `vi.mock`.
- The nginx image MUST serve `.mjs` as JavaScript (`location ~ \.mjs$` in `nginx.conf`). Reason: the pdf.js worker is
  a module script and browsers reject `application/octet-stream`.
- Keep `disableStream: true` (see Streaming).
