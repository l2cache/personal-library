# Reader

The integrated PDF reader. Code in `src/features/reader`.

## Code locations

- `routes.tsx` - the feature's route (`readerFeature`, listed in `app/routes.tsx`).
- `ReaderPage.tsx` - the page at `/books/:bookId/read?page=N`: toolbar, keyboard, outline sidebar, page view.
- `usePdf.ts` - opens the PDF with pdf.js (`PDFJS_ASSETS`: where the support files are); `pdfjs.ts` - the only module
  importing `pdfjs-dist` (worker setup, CSS); `pdfTypes.ts` - type re-exports and `NormalizedRect`.
- `PdfPageView.tsx` - one page: canvas, text layer, highlight overlay, render error.
- `zoom.ts` - zoom steps and the zoom to viewport scale rule.
- `ReaderPageIndicator.tsx`, `pageLabel.ts` - the "p. xii · PDF 14" indicator and `?page=` parsing.
- `OutlineSidebar.tsx` - PDF outline tree and destination resolution. `ReaderSidebar.tsx` - the side panel: the contents
  from the book's sections (`features/contents`) with a Contents / PDF outline switch.
- `HighlightOverlay.tsx` - highlight rectangles and `rectToPixels`; `useReaderHighlight.ts` - what the address asks to mark;
  `ReaderCitationPanel.tsx` - the citation card and the notes beside the page.
- `useBookData.ts` - queries for the book and its page labels (`GET /api/books/{id}`, `GET /api/books/{id}/pages`;
  labels use `staleTime: 30_000`: they change once, when the processing pipeline finishes inferring them, and the
  processing panel refreshes them then).
- `vite.config.ts` (`pdfjsAssets` plugin) - publishes the pdf.js support files under `/pdfjs/`.
- Tests: `ReaderPageIndicator.test.tsx`, `HighlightOverlay.test.tsx`, `ReaderPage.test.tsx` (deep link, history,
  keyboard, page box, outline, zoom; `./pdfjs` mocked), `usePdf.test.tsx`, Playwright `e2e/reader.spec.ts` (generated
  PDFs from `e2e/testPdf.ts`).

## Behaviour

- Each library card and the book page have a "Read" link per book (`/books/{id}/read`). The reader shows one page at a time.
- The page number lives in the URL (`?page=N`). Moving to another page (Previous/Next, page box, keys, outline entry)
  adds a history entry, so browser Back and Forward step through the visited pages. A missing, non-numeric or
  out-of-range `page` is replaced (no history entry) by the page that is shown: page 1. Zoom is not in the URL.
- Toolbar: Previous/Next; a "Go to PDF page" box that moves on Enter or when it loses focus (not on every key, it can
  be cleared while typing, Escape or an invalid entry restores the current page); the indicator; zoom; an Outline
  toggle; a Download link (`/api/books/{id}/file?download=true`).
- Keyboard: ArrowLeft/PageUp and ArrowRight/PageDown change the page unless focus is in a text field or a modifier
  key is held.
- A new page starts at the top of the scroll area (`data-testid="reader-scroll"`).
- Zoom: 50 % to 300 % (`ZOOM_STEPS`). 100 % is actual size: 1 PDF point is 96/72 CSS pixels, so a page shows at its
  physical size on a 96 dpi screen (300 x 450 pt is 400 x 600 px). `viewportScale` converts a zoom to the pdf.js
  viewport scale; there is no other factor.
- Indicator: `p. <label> · PDF <n>` when the page has a printed label, `PDF <n>` otherwise, also while labels are
  loading or unavailable.
- `PdfPageView` exposes `data-testid="pdf-page"` with `data-page-number` and `data-rendered="true"` once canvas and
  text layer are done; the text layer is `data-testid="text-layer"`. A render error other than a cancellation
  (`RenderingCancelledException`) shows `data-testid="render-error"`. When a page is replaced its pdf.js resources
  are released (`PDFPageProxy.cleanup`). The canvas backing store is capped at 16 Mpx; a larger page is rendered at a
  lower resolution.
- Outline: an entry that resolves to a page navigates to it; one that does not (no destination, or a page reference
  pdf.js cannot resolve) shows a message in the sidebar. A PDF without outline shows "This PDF has no outline."

## Summary panel

The toolbar button "Summary" (`reader-summary-toggle`) opens the panel of `features/summaries/ReaderSummaryPanel` above the
outline: the summary of the section that holds the current page, or of the chapter above it when the section is too small for
its own (details in [summaries.md](summaries.md)). The panel follows the page.

## Contents sidebar

When the service found sections that are not synthetic page blocks (`GET /api/books/{id}/sections`, `source` TOC,
OUTLINE or HEADINGS), the sidebar shows them as a tree (`features/contents/TocSidebar.tsx`, `data-testid="toc"`,
entries `toc-entry`): the title, the page as `p. <printed> · PDF <n>`, and a badge for the kinds worth naming (part,
front matter, contents, appendix, bibliography, index, glossary, back matter; not when it repeats the title). A click
goes to the section's first PDF page (history entry like any move). A section whose page could not be found is shown
disabled with "page not found". A segmented control (`sidebar-switch`) switches to the PDF's own outline. While the
sections load the sidebar shows a small loader (`ReaderSidebar.tsx`, `sidebar-loading`), not the PDF outline, so that
it does not flash and then change. When the book has no sections, or only synthetic blocks, the sidebar is the PDF
outline alone. The sections are refreshed when processing reaches a new status (`queryKeys.bookSections`). Tests:
`TocSidebar.test.tsx`, `ReaderSidebar.test.tsx`, `e2e/toc.spec.ts`.

## Text layer

pdf.js's stylesheet defines `--user-unit`, `--total-scale-factor`, `--scale-round-x` and `--scale-round-y` only under
`.pdfViewer .page`, and the text layer sizes itself and every span from them. The reader does not use that class
structure, so `PdfPageView` sets `--scale-factor` and these variables on the page wrapper. `reader.spec.ts` measures
the layer against the page and the span against the glyphs drawn on the canvas (non-default zoom, `/Rotate 90`).

## Streaming and support files

`usePdf` passes `url`, `disableAutoFetch: true` and `disableStream: true` to pdf.js. pdf.js then uses ranged XHR
requests (first 64 KiB, then the end of the file for the cross-reference table, then page chunks) and never downloads
the rest of the book. `disableStream` is required: with fetch streaming pdf.js starts an unranged request and keeps
receiving the whole file. `reader.spec.ts` proves it with a 150 MiB generated PDF by summing the bytes that arrive for
`/file` (Chrome DevTools protocol) and requiring a `206`. Server side:
[service file-streaming](../../../personal-library-service/documentation/catalog/file-streaming.md).

The CMaps (CJK text), standard fonts (PDFs that do not embed them), wasm decoders (JPEG2000, JBIG2) and ICC profiles
of `pdfjs-dist` are copied into the build under `/pdfjs/` by the `pdfjsAssets` plugin and passed to pdf.js through
`PDFJS_ASSETS`; the dev server serves them too. nginx serves `.wasm` as `application/wasm` (its default
`mime.types`); `reader.spec.ts` checks it.

## Links from passages and citations

The reader is opened by the passage search (`?page=N&hl=A-B&gen=G`) and by citation cards (`?page=N&citation=ID&hl=A-B&gen=G`,
the path comes from the service as `citation.readerPath`). `page` is the only parameter that moves the reader; `citation`,
`hl` and `gen` ask for a marked passage and stay in the address when the owner moves to another page (a passage may run
over a page break, and the same address must keep working), until the owner presses Close in the panel (replaces the
history entry without them). Code: `useReaderHighlight.ts`, `ReaderCitationPanel.tsx`, `ReaderPage.tsx`.

- **Citation.** `GET /api/citations/{id}` (`queryKeys.citation`). The service stores the rectangles per page
  (`citation.highlight.pages`) and computes them on the first read for a citation that has none, so the hook only reads
  them. `ReaderPage` passes the rectangles of the page that is shown to `PdfPageView`; a passage over a page break is marked
  on both pages, and the panel offers "Go to PDF page N" for the pages other than the one shown.
- **Search result.** `hl` and `gen` without `citation`: `GET /api/books/{id}/highlight?generation=&start=&end=`
  (`queryKeys.passageHighlight`), computed on demand and not stored.
- **Scrolling.** The page opens at its top; once the page is drawn (`PdfPageView.onRendered`, at its final size) the first
  rectangle is scrolled to the middle of the scroll area (`scrollIntoView`), also again after a zoom.
- **Panel** (`reader-citation-panel`, above the outline; the outline can be closed, the panel stays while the address names a
  passage): title, authors, edition, chapter and section, the pages as the card shows them ("p. 23 · PDF p. 41", so both
  numbers are visible on arrival; the toolbar indicator shows the shown page the same way), the excerpt or "excerpt not
  permitted", the gaps in words, and what is marked: "Marked on PDF pages 41, 42" (`reader-highlight-marked`), with
  "(found again in the current text of the book)" for status `RELOCATED`, and "Partly marked" (`reader-highlight-partial`) when
  the service left out a page it could not match to the PDF. The panel is a landmark (`role="region"`, label "Cited passage").
- **Honesty.** Status `NOT_LOCATED` (citation) shows `reader-highlight-note`: the passage could not be located in the current
  text of the book, nothing is marked, the page is the one the citation was made from. `TEXT_CHANGED` (search link whose text
  generation is gone): the text was extracted again, the passage cannot be marked. A citation that cannot be read shows
  `reader-citation-error`. A citation read without a highlight (the service could not work it out just now) and `NOT_LOCATED` with
  reason `PDF_UNREADABLE` or `NOT_ALIGNED` each get their own sentence in `reader-highlight-note`. In every case the page opens.
- The overlay tints its layer once (`opacity` on the layer, opaque rectangles in it), so overlapping rectangles do not darken twice.
- Tests: `ReaderCitationHighlight.test.tsx` (scaled rectangles, both pages, scrolling, notes, search link), the "a passage
  link" tests of `ReaderPage.test.tsx`, Playwright `e2e/citation-highlight.spec.ts` (rectangles measured over the text layer;
  page numbers) and `e2e/recreation/citation-link.spec.ts` (after recreation with an empty cache).

## Highlight overlay

`HighlightOverlay` takes rectangles normalised to the page crop box as it is displayed:

- basis: the page crop box, as a fraction of its width (`x`, `width`) and height (`y`, `height`), values 0..1;
- orientation: the displayed orientation, that is with the page's own `/Rotate` already applied (the orientation
  pdf.js renders, so the viewport width and height it reports are the displayed width and height);
- origin: the top-left corner of the displayed page;
- axes: x grows to the right, y grows downwards.

`rectToPixels` only scales by the displayed size, which already includes zoom; it never rotates. Worked example: a
300 x 450 pt page with `/Rotate 90` is displayed 450 x 300 pt. The rectangle `{x: 0.1, y: 0.2, width: 0.3, height:
0.05}` is 45 pt from the left, 60 pt from the top, 135 pt wide and 15 pt high in that displayed page; at 100 % zoom
(600 x 400 px) it is `left 60, top 80, width 180, height 20` px.

`PdfPageView` renders the overlay when it is given `highlights`; `ReaderPage` passes the rectangles of the shown page that the
service computed (see above), and the service produces them in exactly this convention
([highlight geometry](../../../personal-library-service/documentation/processing/highlight.md)).

## Rules

- Code outside `pdfjs.ts` MUST NOT import `pdfjs-dist` at run time (type imports are fine); `usePdf.ts` and
  `PdfPageView.tsx` reach it by dynamic `import('./pdfjs')`. Reason: the library screens stay light and jsdom tests
  (which cannot load pdf.js) mock `./pdfjs` with `vi.mock`.
- `usePdf` MUST create the loading task only while its effect is current and destroy it on cleanup. Reason: StrictMode
  and quick navigation unmount before the dynamic import resolves, which would leave a worker behind.
- The nginx image MUST serve `.mjs` build assets as JavaScript (`location ~ ^/assets/.+\.mjs$` in `nginx.conf`,
  scoped so it cannot touch `/api/` or `/v3/`). Reason: the pdf.js worker is a module script and browsers reject
  `application/octet-stream`.
- Keep `disableStream: true` (see Streaming).
- Highlight rectangles MUST be in the displayed orientation described above. Reason: one convention for every
  producer and consumer of rectangles.
