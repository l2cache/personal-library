# Citations

A citation is the passage behind a claim of an answer. In the text it is a small numbered chip; clicking it opens a card.
Code: `src/features/conversations/CitationChip.tsx`, `citationText.ts`, `AnswerBody.tsx`. See
[conversations.md](conversations.md) for how markers become chips.

## The card

`CitationChip` shows the ordinal (`aria-label` and `title` carry the book and pages) and, in a popover, from the
`Citation` the service stored:

- title, authors ("Author unknown" without), edition;
- chapter and section ("Chapter › Section");
- the pages: "p. 23 · PDF p. 41"; over a page break "pp. 23–24 · PDF pp. 41–42"; when the book has no printed number
  there only "PDF p. 41" (and the gap text below says so);
- the excerpt in quotes, or "excerpt not permitted" when the gap `EXCERPT_NOT_PERMITTED` is set (else "no excerpt");
- every gap in words (`GAP_TEXT`): `NO_PRINTED_PAGE` (only the PDF page is known), `NO_EDITION`, `NO_AUTHOR`, `NO_CHAPTER`,
  `SECTION_KINDS_UNKNOWN` (not known whether the section is a chapter, a part or an appendix), `EXCERPT_NOT_PERMITTED`;
- "Open in the reader": a router link to `citation.readerPath`, used exactly as the service gives it.

While the answer is written a marker is a `ProvisionalChip` (outlined, with the label) built from the `passages` event;
it has no card because the citation does not exist yet.

## Reader link

`readerPath` is `/books/<id>/read?page=<first PDF page>&citation=<id>&hl=<charStart>-<charEnd>&gen=<text generation>`.
What the reader does with it is in [reader.md](reader.md): it opens the PDF page; the other parameters are kept in the
address and not used yet (the highlight is a later step).

## Tests

`CitationChip.test.tsx` (both page numbers, PDF page only with its gap, excerpt not permitted, all gaps, ranges),
`AnswerBody.test.tsx` (n-th marker is ordinal n, unknown ordinal is plain text, provisional chips);
e2e `e2e/ask.spec.ts` (fixture book whose printed page is its PDF page minus two; the card shows both numbers and the
link opens the reader at the PDF page).
