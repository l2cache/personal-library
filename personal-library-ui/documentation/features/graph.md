# Knowledge-graph screens

Four drawings of the knowledge graph the processing builds: the library map (`/graph`), the reading order and the concept map of
a book (`/books/:bookId/graph`, and a section of the book page) and the neighbourhood of a concept
(`/concepts/:conceptId/graph`). The service side (what the endpoints answer, the cuts, the notes, the cost):
`personal-library-service/documentation/discovery/graph-views.md`.

## Code locations (`src/features/graph/`)

- `graphModel.ts`: everything that decides how an answer is drawn, with no drawing library: kinds and relation types (colour,
  line style, arrows), strength to width and opacity, the strongest share of each kind, category colours, node sizes, the
  layered positions of the reading order, the union of the neighbourhoods read so far. Pure functions, tested in
  `graphModel.test.ts`.
- `GraphCanvas.tsx` (default export) is the only module that imports Cytoscape.js and fcose. `GraphFrame.tsx` loads it with
  `React.lazy` and adds the zoom / fit / reset buttons and the hover tooltip; `canvasTypes.ts` holds the props and the handle.
  `GraphParts.tsx`: `Legend`, `GraphTables` (the table alternative), `GraphError`, `GraphNotes`.
- Views: `LibraryMapPage.tsx`, `ReadingOrder.tsx` (with `EvidencePanel`), `BookConceptMap.tsx`, `ConceptNeighbourhoodPage.tsx`;
  `BookGraphPage.tsx` (the two book views full width, `?view=order|concepts`), `BookGraphSection.tsx` +
  `bookPageSection.tsx` (the book page section), `routes.tsx` (lazy routes, the "Library map" sidebar entry), `useGraph.ts`
  (query hooks; keys in `shared/queryKeys.ts`).
- Tests: `graphModel.test.ts`, `LibraryMapPage.test.tsx`, `BookGraphs.test.tsx`, `ConceptNeighbourhoodPage.test.tsx`
  (fixtures `graphFixtures.ts`; `fakeCanvas.tsx` replaces the drawing, see Testing); Playwright `e2e/graph.spec.ts`.

## Library choice and bundle

Cytoscape.js (3.35, with `cytoscape-fcose`): a graph library with node and edge styling by data, hit testing, zoom and pan and
a canvas renderer; fcose is its fast force layout (a few seconds at 2,000 nodes). The reading order does not need a layout
library: the service gives the layer of every book, so the columns are computed in `graphModel.ts` and drawn with the `preset`
layout. Alternatives weighed: d3-force alone (no rendering, hit testing or zoom to write), Sigma.js / graphology (WebGL, faster
beyond 10,000 nodes, but the library needs arrows, dashed lines and labels that its renderer draws less well, and the map is at most a few
thousand nodes), elkjs / dagre (a layered layout the service's layers make unnecessary).

The drawing code is a chunk of its own: the routes and `GraphFrame` import it lazily, so the main bundle does not carry it
(the `GraphCanvas` chunk is 569 kB of JavaScript, 172 kB gzipped, next to a main bundle of 948 kB and the pdf.js chunk of 444 kB; loaded when the first graph screen is shown and then cached).

## What is shown

- **Library map.** Books are nodes: colour by the first category (a legend lists them; when no book has a category, by the first collection, and when there is neither the legend says that everything is one colour), size by the number of concepts, a dashed
  orange border for a book read in part. Four kinds of link can be switched on and off: Overlap (solid) and Shared concepts
  (dotted) without arrows, Cites (dashed) and Builds on (solid) with an arrow from the book that cites or needs to the book that is
  cited or teaches. Strength is drawn as width and opacity and is comparable within one kind only (the legend says so). The
  collection, the category and "Links per book" are sent to the service; "Links shown" (all, the strongest half, the strongest
  quarter of each kind) is applied in the browser, and a map of more than 1,500 links starts at the strongest half. The count says what the browser cut ("1,400 of 2,800 links shown"). A new filter keeps
  the earlier map, dimmed, with "Updating the map" until the answer arrives. Above the
  drawing, `graph-cut` lines say what the service cut ("1,000 of 6,200 builds on links shown") and every note of the answer
  (`BOOKS_NOT_READY`, `EDGES_LIMITED`, `AGGREGATES_STALE`, ...) is shown. Hover shows title, authors and concept count; a click
  selects the book (the address keeps `?book=`) and opens a panel with the title as a link to the book page, categories, the
  partial marker, its strongest links (each selects the other book) and the buttons "Show reading order" and "Show concept map".
  "Find a book" searches titles and authors and centres the book. Nothing ready: "No book is ready for discovery yet"; a scope
  without ready books says so.
- **Reading order.** Layers from the service: the books to read before at the left, the book in the middle, the books that build
  on it at the right ("one step each way" or "two steps"). On every screen an arrow points from the book that builds on or cites to the book it builds on or cites; here a builds-on
  edge therefore points from right to left and is labelled with the number of prerequisites. Two books that build
  on each other have two opposite edges that curve apart, and the evidence panel says so. Clicking an edge opens the evidence:
  for builds-on each prerequisite concept (a link to its neighbourhood), the concept it is needed for, how many books state it,
  and where the foundation teaches it and where the builder needs it (reader links with the passage); for a citation the cited
  works with the reader link to where the book names them. An edge without evidence says that only the strongest edges carry it.
  Clicking a book offers its own reading order. No link: the service's `NO_DEPENDENCIES` text.
- **Concept map.** The book's most mentioned concepts (30 to 200): size by mentions, an orange ring for a concept other books
  speak of too, the four relation types (Part of and Prerequisite of with arrows, Contrasts with dashed with two arrows,
  Alternative to dotted) switchable, a count "N of M concepts, K relations shown". A concept opens a panel with the description,
  mentions by kind, how many other books speak of it, the reader link to its strongest mention and "Explore concept".
- **Concept neighbourhood.** The concept in the middle, its related concepts by type and direction, the books that speak of
  it as small orange squares. Selecting a concept shows it in the panel; "Open neighbourhood" there reads its neighbourhood and merges it into the drawing in place (at most 8 concepts are open at once, then the page says so)
  (every concept once, a relation read from both ends once; the opened concepts get another colour; new nodes start beside a node they are linked to and the layout runs for them). The breadcrumbs list what was
  opened (a click closes everything after it), "Back" closes the last one, a neighbour that cannot be read shows an error with
  "Close it". The panel lists the relations of the selected concept in words ("is a prerequisite of", "has as a part") with
  the number of books that state each, and the books that speak of it with reader links. Reached from the concept map ("Explore
  concept"), from the evidence of a builds-on edge, and from "Explore as a graph" of Trace connections
  ([discovery.md](discovery.md)).
- **Book page.** The section "Knowledge graph" ([book-page.md](book-page.md)) opens the reading order and the concept map in two
  tabs; nothing is read and the drawing code is not loaded until the reader opens it. "Open larger" leads to
  `/books/:bookId/graph`.

## Common behaviour

- Legend on every drawing; zoom in, zoom out, Fit and Reset (the layout again) as buttons; mouse wheel and drag for the rest.
- Keyboard and screen readers: every drawing has a "Table" tab that lists the same books or concepts (the map's table has the category or collection) and links with their kind, direction and strength or number of books (`GraphTables`,
  buttons select a node, "Show evidence" opens an edge); the canvas is not a tab stop (it has no keyboard action) and carries an `aria-label` that says where the table is.
- Light and dark follow the Mantine colour scheme (label colours and outlines are rebuilt, the palette is colour-blind safe and
  the line style and arrows carry the meaning without colour).
- Narrow windows (below 62em): the drawing is full width and the side panel is a bottom drawer.
- States: loading, empty (each view says why), error with the service's detail (`GraphError`, with "Try again" on the map).

## Performance

Titles appear when zoomed in (or on hover and selection); a graph of more than 1,200 edges hides its edges while panning and
zooming and keeps a texture of the picture. A graph of more than 600 nodes uses fcose in draft quality and is always laid out from
scratch: starting the layout from the earlier positions took over 30 s at 2,000 nodes and 4,000 edges. The drawing writes
`data-layout-ms`, `data-nodes`, `data-edges`, `data-stacked` (nodes sharing a position with another: a layout that did not run) and `data-ready` on its container (the specs wait for `data-ready`).

Measured in headless Chromium (1400 x 900, synthetic clustered data, the development server): 250 books and 2,800 links (every
link drawn): layout 2.0 s, panning and zooming at 60 frames per second (95th percentile frame 16.8 ms, worst 150 ms); the
default view of the same map (the strongest half, 1,400 links): layout 1.1 to 1.3 s; 2,000 books and 2,000 links: layout 1.2 s,
95th percentile frame 16.8 ms; 2,000 books and 4,000 links: layout 1.2 s, 95th percentile frame 50 ms, worst 630 ms.

## Testing

jsdom has no canvas, so unit tests replace the drawing with `fakeCanvas.tsx` (`vi.mock('./GraphCanvas', ...)`): nodes and edges
as buttons carrying their layout position, colour and arrow as attributes. They cover the mapping, the toggles, the filters sent to
the service, the panels, the evidence, the expansion in place and the empty and error states. The real drawing is covered by
`e2e/graph.spec.ts` (a real canvas with the node count, the table, the book page section, the neighbourhood).

## Rules

- A view MUST draw from `graphModel.ts` and never style a node or edge itself. Reason: the kinds, the arrows and the strength
  scale are one vocabulary across the four screens, and only the model is testable without a canvas.
- Only `GraphCanvas.tsx` imports Cytoscape, and only through `React.lazy`. Reason: the library stays out of the main bundle.
- The canvas lays out again when `layoutKey` changes and whenever the set of nodes changes, so an answer that arrives later than the key (an opened concept) is never left unplaced. A layout still running is stopped first. Reason: a layout keyed only by the parent's state missed nodes that arrived with a later response.
- Nodes and edges are matched by id (`edgeKey`, `dependencyKey`); a selection that is not in the data draws nothing.
- A new view MUST offer the table alternative and say why it is empty.
