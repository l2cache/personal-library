# Comparison view

How an answer of intent COMPARE is shown: a column per author, the confirmed disagreements, those that were not
confirmed, and the evidence of each author on its own. Behavior of the service: `personal-library-service/documentation/conversation/comparison.md`.

## Code locations

- `src/features/conversations/ComparisonView.tsx` (columns, banners, disagreement table, left-out lists, checks line),
  `EvidencePanel.tsx` (tabs per author), `AnswerCard.tsx` (shows the view instead of the text when the message has a
  `comparison`), `intents.ts` (the "Compare authors" entry: scopes selected books, collection, library).
- Tests: `ComparisonView.test.tsx`, `EvidencePanel.test.tsx`, fixtures `comparisonFixtures.ts`; Playwright `e2e/compare.spec.ts`.

## What is shown

- One column per voice (author): name, books, then Definitions, Assumptions, Limitations, Positions, empty categories
  omitted. An item shows its citation chips (`CitationChip`). A voice without passages shows an empty column that says so.
- A banner for the outcomes: nothing found (no columns), only one author addresses the question, not enough to compare
  (several authors have passages but fewer than two kept a statement), the authors do not address the same topic (the
  columns are still shown), otherwise the relation note.
- A column of an author whose passages gave no kept statement says "Nothing could be extracted from this author's passages"
  and, with the count of that author's left-out statements, a link that opens the folded list of left-out statements; it is
  not the empty column of an author without passages.
- Disagreements: a table with the point and each side's text and chips. When none was confirmed the view says so, and says
  when the check was not available. Without a claim check (library-first and general grounding) a note says that a
  disagreement rests on the check of the two statements alone.
- "Proposed disagreements that were not confirmed" and "Statements left out" are folded lists, each entry with its
  reason and, when the service gives one, the detail (what the model wrote as author, which labels are no passage). The
  reasons are in words (a statement repeating another of the same author is left out as a duplicate; for a disagreement:
  the check found the statements agreeing, alternative or unrelated, was not sure, could not be made, or a side
  is not supported by its passage).
- An item the claim check doubted carries the badge "not supported by the passage".
- Coverage notes name authors that were not compared (limit) and authors without passages.
- A line states what was checked (statements, repair, citations of another author's book that were removed).
- "Evidence by author": tabs for authors with passages; each lists only the citations whose `bookId` is one of that
  author's books, with pages, excerpt and "Open in the reader".

## Rules

- A chip is shown only when the citation with that ordinal has the item's own label; otherwise nothing is drawn (match by
  identity, not by position).
- A stored comparison that the service could not read (`message.comparisonProblem`) is not shown as structure: the text of
  the answer is shown with a note that the structured comparison could not be read.
- While the answer is still streaming the plain text is shown; the comparison replaces it when the message is complete.
- The phase `VERIFYING` is shown as "Verifying disagreements".
