# Highlight geometry

Where a stretch of a book's text is drawn on its pages: rectangles, computed from the PDF. Module `processing`. Citations
store the result ([../conversation/citations.md](../conversation/citations.md)); the search page asks for it on demand.

## Code locations

- `processing/HighlightService` - `rectangles(book, generation, charStart, charEnd)`, `activeGeneration`, `activeText`.
- `processing/internal/PdfTextExtractor.geometry` - extracts chosen pages again with the position of every glyph;
  `PdfTextExtractor.glyph` turns a PDFBox `TextPosition` into a `Glyph` of the displayed page.
- `processing/internal/GlyphAlignment` - matches the stored text of a page to its glyphs and merges them into line
  rectangles.
- `processing/web/HighlightController` - `GET /api/books/{id}/highlight?generation=&start=&end=` (nothing is stored).
- Tests: `HighlightGeometryTest` (pixels of rendered pages, every rotation, crop box not at the origin),
  `CitationHighlightIT`, `CitationLinkAfterCacheWipeIT`.

## Flow

1. The pages that overlap `[charStart, charEnd)` are read from `book_page` (code point offsets, see
   [text-extraction.md](text-extraction.md)); the generation must be the active one of `book_text`, otherwise the outcome
   is `TEXT_CHANGED`.
2. The PDF is opened through the cache (`CacheDirectory.openPdf`), which materialises it from the large object when the
   cache is empty. Those pages are extracted again by `MarginStripper`, the stripper that made the stored text, with the
   glyphs kept in the order of the text: the same layout, so reading order is the stored order.
3. `GlyphAlignment` pairs the non-white-space characters of the **stored** text with the glyph stream: the text only
   lacks characters the extraction removed (a hyphen at a line end, soft hyphens, control characters), gains white space
   and folds ligatures, so a greedy match with a six-character look-ahead pairs them. Quality is judged per **cited
   range** (`GlyphAlignment.usable`): its first and last visible characters must have a glyph and at least 90 % of its
   visible characters; a page that fails is left out of the result and the result is `partial`; no page left is
   `NOT_ALIGNED`. A PDF that cannot be opened or parsed is `PDF_UNREADABLE` (an outcome, not an exception).
   **Page furniture** (running header and footer lines, `PageFurniture.find`) inside the range is not marked.
   `HighlightService.rectangles(bookId, generation, List<Range>)` computes several ranges of one book with one open PDF.
4. The glyphs of the range are merged per visual line (same line: vertical overlap of at least half the smaller height and
   a gap of at most 1.5 line heights); one rectangle per line, slightly padded (10 % above, 22 % below, for descenders).
   A passage over a page break gives rectangles on both pages (`HighlightPage` per page).

## Coordinates

Rectangles (`HighlightRect`) are **fractions (0..1) of the page crop box as displayed**:

- basis: the crop box (pdf.js and PDFBox both use the crop box clipped to the media box), so a crop box that does not
  start at the origin is handled: PDFBox translates glyphs by the crop box's lower-left corner before they reach us;
- orientation: the displayed one, the page's own `/Rotate` applied (a page of 300 x 450 pt with `/Rotate 90` is 450 x 300);
- origin: top-left, x to the right, y downwards.

`PdfTextExtractor.glyph` does the conversion from the text matrix (user space of the crop box, y up) with the page rotation
(0: `x = xu, y = H - yu`; 90: `x = yu, y = xu`; 180: `x = W - xu, y = yu`; 270: `x = H - yu, y = W - xu`, with `W`, `H`
the unrotated crop box size). The box of a glyph is its advance width along the text direction by its height above the
baseline. It never uses `getXDirAdj`/`getYDirAdj`: those are adjusted to the direction of the text, not to the display,
and differ from the display for text that is turned against the page. Because the result is a fraction, it does not
depend on the zoom: the UI multiplies it by the displayed size (see the UI's reader topic).

## Rules

- Rectangles MUST be computed from the stored text and the glyphs of the same extraction code; `MarginStripper` is the only
  place that orders glyphs. Reason: a second ordering would map characters to the wrong glyphs.
- A change of the page's layout or text (an `OUTPUT_VERSION` bump) MUST NOT invalidate stored rectangles: they are
  geometry of the PDF, which does not change. Only the character range of a citation is tied to a generation.
- The extraction for rectangles MUST NOT write anything and MUST NOT call a model.
- Vertical text (a line turned by 90 degrees against the displayed page) is merged into runs of glyphs that stack in one
  column (`GlyphAlignment.sameColumn`), so it gives a few rectangles, not one per glyph.
- `HighlightService.ALGORITHM_VERSION` MUST be raised with every change of alignment, thresholds or merging: stored citation
  highlights carry it and are recomputed when it differs.
- `GET /api/books/{id}/highlight` answers 400 (`HIGHLIGHT_RANGE_INVALID`) for an empty or negative range, more than 200,000
  characters or more than 40 pages; the response has `partial`. Horizontal text on rotated pages (the usual case:
  the content is turned with the page) is exact.
