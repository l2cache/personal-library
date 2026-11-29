# Citations

A citation is the passage behind a claim of an answer. In the text it is a small numbered chip; clicking it opens a card.
Code: `src/features/conversations/CitationChip.tsx`, `citationText.ts`, `AnswerBody.tsx`, `ExcerptPolicyControl.tsx`. See
[conversations.md](conversations.md) for how markers become chips: a chip stands where the service says the citation's
marker is, and nowhere else.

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
it has no card because the citation is not made while the answer is written.

## Reader link

`readerPath` is `/books/<id>/read?page=<first PDF page>&citation=<id>&hl=<charStart>-<charEnd>&gen=<text generation>`.
What the reader does with it is in [reader.md](reader.md): it opens the PDF page, marks the passage (rectangles stored with the
citation) and shows the citation beside the page; the address keeps working after the containers were recreated with an
empty cache.

## Excerpts in citations

How much of a passage a citation quotes is a setting of the book: full, short (at most 400 characters) or none (the
citation names the place only and carries the gap `EXCERPT_NOT_PERMITTED`). `ExcerptPolicyControl` is a section of the
book page (`bookPageSection.tsx`, area body) with the three choices and a sentence for each; it reads and writes
`/api/books/{id}/excerpt-policy`. The policy is copied into each citation when the answer is made: changing it affects
the answers made afterwards, not the stored citations.

## Tests

`CitationChip.test.tsx` (both page numbers, PDF page only with its gap, excerpt not permitted, all gaps, ranges),
`AnswerBody.test.tsx` (a chip only at the position the service gives, plain text otherwise, provisional chips),
`ExcerptPolicyControl.test.tsx`;
e2e `e2e/ask.spec.ts` (fixture book whose printed page is its PDF page minus two; the card shows both numbers and the
link opens the reader at the PDF page).
