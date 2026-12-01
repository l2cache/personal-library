# Discovery: compare approaches (conflicts and alternatives)

How different authors answer the same problem: `POST /api/discovery/conflicts {topic, model?}` (opinions that cannot both hold)
and `POST /api/discovery/alternatives {topic, model?}` (different solutions that can both be right). Both store a run
(`kind` `CONFLICTS` or `ALTERNATIVES`, result in `run.approaches`, `201`), use only books ready for discovery and explain an
empty result with notes; the rules they share with the other queries (coverage, notes, run storage, citations, `model`,
`400 DISCOVERY_INPUT_INVALID | MODEL_SELECTION_INVALID | MODEL_NOT_IN_CATALOG`) are in [starting-points.md](starting-points.md).
Code: `discovery/internal/ApproachesFinder`, records `DiscoveryRun.ApproachesResult`, `ApproachItem`, `ApproachSide`, `Assumption`,
`RejectedPair`, `Voice`; prompt `prompts/discovery/approaches.md` (structured output `schemas/approaches.json`); the decision
`knowledge/position-stance` (see [../conversation/comparison.md](../conversation/comparison.md), `knowledge/PositionStances`).
Tests: `ConflictsIT`, `AlternativesIT` (base `AbstractApproachesIT`).

## Flow

1. **Voices.** The ready books are grouped by `AuthorUnits` (the author set of the catalog; a co-authored book is a voice of
   its own, a book without author is its own voice, see the comparison document). Fewer than two voices: note
   `NOT_ENOUGH_AUTHORS`, no model call. `result.voices` names them (at most 20).
2. **Concepts.** `Evidence.gather` matches the topic to concepts (name, alias, nearness) and searches the passages for it. No
   concept the ready books speak of: `NO_CONCEPT_MATCH`.
3. **Candidate pairs, no model.** For each matched concept and each voice the statements recorded for it
   (`concept_mention.statement`, kinds other than `MENTIONS`, of the book's current text) are ranked: a statement whose chunk is in
   a passage the search found for the topic first, then `DEFINES`, `EXPLAINS`, `APPLIES`, `CRITIQUES`, then reading order; the best
   2 per voice are kept. Statements of two voices on the same concept are a pair. No pair: `NO_COMPARABLE_STATEMENTS` (a concept
   one author speaks of, or that books only mention, cannot be compared). The pairs are ordered by the concept's rank in the
   match, then by statement rank; at most 20 are judged. When there are more, `ApproachesFinder.diverse` chooses them so that
   every author is compared before any is compared again (pairs of two authors not compared yet first, then pairs that bring
   one, then the rest in order); the note `PAIRS_LIMITED` says how many were found and names the authors left out for lack of
   room, `pairsFound` counts all of them. A pair
   whose passage is not in the current text of a book ready for questions is left out (`PASSAGES_NOT_READABLE`).
4. **Stance.** One call of `PositionStances.judge` (choice `conflicting | alternative | agreeing | unrelated`, accepted at 0.6)
   with the topic and the two statements with their passages (`answer.stance` in the call log, purpose `DISCOVERY_CONFLICTS` or
   `DISCOVERY_ALTERNATIVES`). A pair is an **item** only when the decision chose the relation asked for and was sure. Every other
   judged pair is in `rejected` (at most 20) with its stance and the reason `OTHER_STANCE`, `NOT_SURE` or `NOT_VERIFIED` (the
   decision gave no answer: never counted as a stance). A decision that cannot be made at all gives `STANCE_UNAVAILABLE` and no
   item. Pairs judged as the other relation are counted in `PAIRS_OF_OTHER_KIND` (the answer of the other view). Nothing
   confirmed: `NO_CONFLICTS` / `NO_ALTERNATIVES`, no generation call (`synthesis: NONE`).
5. **Synthesis.** For the items the model (`discovery/approaches`, two tries, optional `model`) writes a `title` and, per side
   (author A1/A2 of the pair), a `position` and up to 3 `assumptions` from the labelled passages of that side only. A label that is
   not a passage of that side is dropped; a side without a valid label states nothing (`position: null`, `support: NONE`) and
   shows the recorded statement alone. Position and assumptions go to `answer/claim-support` against exactly the passages they
   cite (`GroundedEvidence.check`): `support` is `SUPPORTED`, `UNSUPPORTED` (shown marked, never removed), `UNCHECKED` or `NONE`;
   notes `STATEMENTS_NOT_SUPPORTED`, `CLAIM_CHECK_UNAVAILABLE`. A model that cannot be asked: `synthesis: UNAVAILABLE` with
   `synthesisProblem`, the items keep the recorded statements.
6. **Result.** Each `ApproachItem` has the concept, the title, the decision's confidence and two `ApproachSide`s: voice, book
   (`partial` shown, note `BOOK_PARTLY_READ`), the recorded statement with its kind, the position, the assumptions, the
   ordinals of the run's citations of the position (`citations` are of the side's own book) and `readerPath` that opens the
   reader at the recorded statement.

`DiscoveryStubs` answers `discovery/approaches` offline (test words in the topic: `UNSUPPORTED`, `FOREIGNLABEL`, `BADJSON`,
`GENFAIL`); the stance stub decides by words in a statement (`AGREEING`, `ALTERNATIVE`, `UNRELATED`, `UNSURE`, `STANCEFAIL`),
a plain pair is `conflicting`.
