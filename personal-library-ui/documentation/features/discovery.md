# Discovery page

`/discovery`: find books for a subject, see what to understand first, ask what to read next, and trace where the books speak
of the same concept. Behavior of the service: `personal-library-service/documentation/discovery/starting-points.md` and
`connections.md`.

## Code locations

- `src/features/discovery/DiscoveryPage.tsx` (coverage line, the two tabs, the `mode`/`question` link),
  `DiscoveryStartingPoint.tsx` (the three queries), `ConceptChapters.tsx` (`TraceConnections` and the chapters of a concept),
  `RunView.tsx` (the three result views), `RunNotes.tsx` (notes, `BookLine`), `useDiscovery.ts` (hooks), `routes.tsx`.
- Tests: `DiscoveryStartingPoint.test.tsx`, `ConceptChapters.test.tsx` (fixtures `discoveryFixtures.ts`); Playwright
  `e2e/discovery-start.spec.ts`.

## What is shown

- **Coverage line** (from `GET /api/discovery/overview`): how many books are ready for discovery, how many concepts they speak
  of and share, the notes about books that are not used or were read only in part, and a sparse-graph note when the ready
  books share no concept. It is shown before anything is asked, so an empty result is never the first explanation.
- **Find a starting point**: a selector for "Books on a subject", "What to understand first" and "What should I read next?",
  a text box and a submit button; the answer of the service is shown as it is stored.
  - Books on a subject: the ranked books with score, evidence line, citation chips (`CitationChip`, found by ordinal in the
    run's citations), the places of the concepts as reader links, "Read in part" on a partly read book, and a folded list of
    ready books with nothing on the subject.
  - What to understand first: the concepts of the topic, the overview, and the steps indented by depth with the books that
    state them, the explanation and its chips; an explanation the claim check doubted stays visible with the badge
    "not supported by the passage", and one the check could not run for carries the neutral badge "not checked". A step
    or book without a text says that none was written. Without steps the places where the topic is explained are listed.
  - What should I read next: each book with its reason and chips, the basis, the cautions (overlap with a finished book, and
    so on), a book listed without a reason says why (`data-testid="next-read-no-reason"`: no passage bears on the question, no reason its
    passages support, or the model could not be asked), a folded list of the unfinished books that bear on nothing
    (`next-without-evidence`) and one of the finished books that are not suggested. When a topic has a single prerequisite the view
    says there is no order to describe (`overview-not-needed`).
- **Notes** (`RunNotes`, `data-testid="run-note"`, `data-code`) come first in every result: they say why a result is empty,
  limited or partial.
- **Trace connections**: a concept search with a switch "Only concepts that several books speak of" (on by default); an empty
  list says that no concept is spoken of by more than one ready book. The chosen concept shows its books, each with the
  sections that speak of it (heading path, page, mentions, kinds, what the author says) as links that open the reader at the
  mention, the notes (one book only, partly read) and the books that are not used.
- A conversation with a question offers "What should I read next?" (`data-testid="read-next"`): it opens
  `/discovery?mode=next&question=<its newest question>`, and the page asks at once.

## Rules

- A chip is drawn only for a citation that the run holds with that ordinal; otherwise nothing is drawn.
- Errors of the service (`DISCOVERY_INPUT_INVALID`, a failed model call) are shown as the problem, never as an empty result.
