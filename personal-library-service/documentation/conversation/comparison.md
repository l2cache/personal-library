# Comparison of authors (intent COMPARE)

What each author says about a question, side by side: definitions, assumptions, limitations and positions per author,
every item citing passages of that author's own books, and the disagreements between authors that a separate check
confirmed. The flow around it (grounding modes, labels, events, citations) is that of
[answering-and-grounding.md](answering-and-grounding.md); the intent mechanics are in [intents.md](intents.md).

## Code locations

- `conversation/Comparison` (the public record stored with the message: outcome, authors, items, disagreements, rejected
  disagreements, dropped items, coverage, checks), `Message.comparison`.
- `conversation/internal/CompareService` (retrieval per author, generation, validation, claim check, stance check, text),
  `CompareUnits` (books to authors), `CompareResultValidator` (rule checks), `ComparisonText` (the Markdown rendering),
  `CompareStubs` (offline answers), `ClaimSupport.checkItems` (strict-mode check of items).
- `knowledge/PositionStances` (the reusable stance decision), `knowledge/internal/StanceStubs`.
- `conversation/AnswerService.Run.compare` (the flow), `IntentRouter.options` (when Auto may choose COMPARE).
- Prompts: `prompts/answer/compare.md` (JSON output, `schemas/compare.json`), `answer/repair-comparison.md`
  (`schemas/compare-repair.json`), decision `knowledge/position-stance.md`.
- Tests: `CompareResultValidatorTest`, `CompareIT`, `CompareRoutingIT`, `DisagreementVerificationIT` (base
  `AbstractCompareIT`), `IntentRoutingTest`; UI `ComparisonView.test.tsx`, `EvidencePanel.test.tsx`, Playwright
  `compare.spec.ts`.

## The unit of comparison is the author

Books are grouped into voices by the normalised author names of a book (`CompareUnits`: accents and case ignored,
punctuation collapsed, so "Alice Author" and "alice  AUTHOR" are one author). Books of one author are one voice, because
the question is what an author holds, not what one volume says. A book with no author is a voice of its own, named by its
title. A comparison needs at least two voices in the scope: with one book or one author the request is refused with
`INTENT_SCOPE_UNSUPPORTED`, and Auto does not offer COMPARE (`IntentRouter.options`).

## Flow

1. The scope is resolved and the question condensed as for any answer. `CompareService.gather` retrieves per voice, not
   across the scope: a quota of passages per author (5) from the voice's own books, so one prolific author cannot crowd
   out another. Passages the relevance filter kept only to fill its minimum are not used. At most 6 voices are compared;
   the rest are named in `coverage.omitted`, voices without relevant passages in `coverage.withoutEvidence`.
2. Outcomes: `NOTHING_FOUND` (no voice has passages: no model call, a fixed text), `ONE_SIDED` (one voice has: its column
   is shown, the others are empty, no stance check), `COMPARED`.
3. Generation (`answer/compare`, JSON). The model gets the passages grouped by author, labelled `P1...`, and returns per
   author `definitions`, `assumptions`, `limitations`, `positions` (items with text and labels), the topic relation
   (`SAME_TOPIC`, `RELATED`, `DIFFERENT_TOPICS`) and proposed disagreements naming two items of two authors. Invalid JSON
   or a cut-off answer is asked for once more; a second failure ends the message `FAILED` with `COMPARISON_INVALID` and
   no comparison.
4. Rule checks (`CompareResultValidator`), no model: a label of another author is removed from the item; an item left with
   no label of its own is dropped (`NO_OWN_CITATION`), never moved to the author whose passage it cites; empty text or an
   unknown author is `INVALID`; at most 5 items per author and category (`OVER_LIMIT`); a proposal must name two existing
   items of two different authors (otherwise counted in `checks.disagreementsMalformed`), at most 6 proposals are kept.
5. Strict mode only: every item is checked against its own passages with the `supported` question of
   `answer/claim-support` (`ClaimSupport.checkItems`); an item without a label is doubted without a question. Flagged
   items go to one repair pass (`answer/repair-comparison`) that may reword an item with its own labels or remove it
   (`REMOVED_BY_REPAIR`); an item that stays flagged is kept, marked `UNSUPPORTED`, and listed in
   `unsupportedClaims`. Outside strict mode items are `NOT_CHECKED` and `checks.claimCheck` is `SKIPPED`. When the check
   cannot run, `report.support` is `UNAVAILABLE` with the reason.
6. Stance check (phase `VERIFYING`): each proposal goes to `PositionStances.judge`, the decision `knowledge/position-stance`
   (options `conflicting`, `alternative`, `agreeing`, `unrelated`, accepted at 0.6) given the topic and the two statements
   with their passages. Only an accepted `conflicting` stays in `disagreements`. The rest are `rejectedDisagreements` with
   a reason: `OTHER_STANCE`, `NOT_SURE`, `NOT_VERIFIED` (the decision failed or refused: never accepted), `SIDE_UNSUPPORTED`
   (a side was flagged by the claim check). The decision's inputs are generic (topic, two author-labelled statements with
   passages), so another feature can judge a pair the same way.
7. The comparison is rendered to Markdown (`ComparisonText`) as the message content, with one `[Pn]` marker per cited
   passage after each item; the markers become the message's citations by the ordinary parser, and each item records the
   ordinals of its citations. The text is sent as one `Delta`.

## Storage

`message.structured` holds the `Comparison` JSON (read through the tolerant `ConversationStore.comparison`: an unreadable
document gives `null` and the text still shows). The message tree is unchanged: asking the same question again as
`ANSWER` creates a sibling answer; the COMPARE answer keeps its comparison and citations, and a message with another
intent has `comparison = null`. The snapshot records the prompt versions of `answer/compare`, `answer/repair-comparison`
(strict) and `knowledge/position-stance`.

## Language

`answerLanguage` is passed to the prompt as for other intents, so topic, relation note, item texts and summaries follow
the language of the question; field names and enum values stay in English. The English headings of the rendered text are
the only fixed words (the UI shows the structure, not this text).

## Limits to know

- An item with several sentences gets its markers after the last sentence, and the claim check judges the item as a whole.
- The passage text given to the model is cut to the characters the excerpt settings allow.
- Auto routes to COMPARE only when the scope holds at least two authors; with one the option is not offered.

## Stub keywords

`CompareStubs` (question words): `CROSSCITE`, `ONLYFOREIGN`, `OVERLIMIT`, `UNSUPPORTED` (with the repair stub's `KEEPME`,
`REMOVEITEM`, `REPAIRFAIL`, `REPAIRBAD`), `DIFFERENTTOPICS`, `BADREF`, `SAMEAUTHOR`, `MANYDISAGREE`, `BADJSON`,
`BADJSONONCE`, `TRUNCATE`; `StanceStubs`: `AGREEING`, `ALTERNATIVE`, `UNRELATED`, `UNSURE`, `STANCEFAIL`. They live only
in the stub beans.
