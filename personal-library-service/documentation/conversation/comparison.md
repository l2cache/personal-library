# Comparison of authors (intent COMPARE)

What each author says about a question, side by side: definitions, assumptions, limitations and positions per author,
every item citing passages of that author's own books, and the disagreements between authors that a separate check
confirmed. The flow around it (grounding modes, labels, events, citations) is that of
[answering-and-grounding.md](answering-and-grounding.md); the intent mechanics are in [intents.md](intents.md).

## Code locations

- `catalog/AuthorUnits` (who is "the same author": the unit of comparison), `Author.normalize` (the one folding rule).
- `conversation/Comparison` (the public record stored with the message: outcome, authors, items, disagreements, rejected
  disagreements, dropped items, coverage, checks), `Message.comparison` and `Message.comparisonProblem`.
- `conversation/internal/CompareService` (retrieval per author, generation, validation, claim check, stance check, text),
  `CompareResultValidator` (rule checks), `ComparisonText` (the stored text), `CompareStubs` (offline answers),
  `ClaimSupport.checkItems` (strict-mode check of items).
- `knowledge/PositionStances` (the reusable stance decision), `knowledge/internal/StanceStubs`.
- `conversation/AnswerService.Run.compare` (the flow), `IntentRouter.options` / `hasSeveralAuthors` (when Auto may choose
  COMPARE and when a request for one is refused).
- Prompts: `prompts/answer/compare.md` (JSON output, `schemas/compare.json`), `answer/repair-comparison.md`
  (`schemas/compare-repair.json`), decision `knowledge/position-stance.md`.
- Tests: `CompareResultValidatorTest`, `ComparisonTextTest`, `CompareServiceTest`, `CompareIT`, `CompareRoutingIT`,
  `CompareLargeScopeIT`, `DisagreementVerificationIT` (base `AbstractCompareIT`), `AuthorUnitsIT`, `IntentRoutingTest`,
  `ApiSchemaNamesIT`; UI `ComparisonView.test.tsx`, `EvidencePanel.test.tsx`, Playwright `compare.spec.ts`.

## The unit of comparison: the author unit of the catalog

`AuthorUnits` groups books by the **set of their catalog authors** (`book_author` rows; an author is the `author` row, whose
`normalized_name` is unique, see [../catalog/book-aggregate.md](../catalog/book-aggregate.md)). Two books are one voice when
they have exactly the same authors, in any order. The unit is computed over **all** the books the scope consults
(`ScopeResolution.bookIds`), not over the 200 that the resolution lists, with one query; "at least two authors" is a counting
query that stops at two (`AuthorUnits.countUnits`), so a library of thousands of books is not read into memory for it.

Decisions and their limits:

- **A co-authored book is a voice of its own**, named by all its authors ("Anna, Boris"); it is neither Anna's nor Boris's.
  The alternative, counting it as evidence of each of its authors, was rejected: a passage would then be evidence for two
  voices, "an item cites only its own voice's books" would stop separating anything, and two co-authors of one book would
  appear to disagree with each other. The cost: a book by Anna and Boris and a book by Anna alone are compared as two
  voices although Anna is in both, and the comparison does not show what Anna alone holds in the co-authored book. The same
  holds for an edited volume: its recorded authors (editors or contributors, roles are not told apart) are its voice; a
  chapter by another contributor is not told apart.
- **A book without any recorded author is a voice of its own**, named by its title, because nothing says whose voice it is.
- **Name variants are different authors** until the owner corrects the name ("V. Subramaniam" and "Venkat Subramaniam";
  "Tolkien, J.R.R." and "J.R.R. Tolkien"); case, accents (Latin, Greek and Cyrillic), spacing and periods in initials are
  folded (`Author.normalize`). **Two people with one name are one author.**
- A comparison needs at least two voices in the scope: with one book or one author the request is refused with
  `INTENT_SCOPE_UNSUPPORTED`, and Auto does not offer COMPARE. Scope kinds `BOOK` and `SECTION` never fit.

## Flow

1. The scope is resolved and the question condensed as for any answer. `CompareService.gather` retrieves per voice, not
   across the scope: one search over the scope, then at most 5 passages per voice from the voice's own books, so one
   prolific author cannot crowd out another. Passages the relevance filter kept only to fill its minimum are not used. At
   most 6 voices are compared; the others are named in `coverage.omitted` (voices with passages that did not fit) and
   `coverage.withoutEvidence` (voices without passages that are not a column), at most 10 names each and the total as a
   count. `coverage.authorsInScope` counts all the voices of the scope. A voice without passages is an empty column listing
   at most 20 of its books.
2. Outcomes (`Comparison.ComparisonOutcome`): `NOTHING_FOUND` (no voice has passages: no model call, a fixed text), `ONE_SIDED`
   (one voice has passages: its column is shown, the others are empty, no stance check), `INCOMPLETE` (several voices have
   passages but fewer than two have a statement that kept its citations: a voice whose statements were all dropped is
   shown as "nothing could be extracted", and the comparison is not presented as made), `COMPARED`.
3. Generation (`answer/compare`, JSON). The model gets the passages grouped by author, labelled `P1...`, and returns per
   author `definitions`, `assumptions`, `limitations`, `positions` (items with text and labels), the topic relation
   (`SAME_TOPIC`, `RELATED`, `DIFFERENT_TOPICS`) and proposed disagreements naming two items of two authors. Invalid JSON
   or a cut-off answer is asked for once more, with a shorter answer requested (3 statements per category instead of 5:
   the usual reason for a retry is the output limit, and the validator holds the retry to the limit the model was told);
   a second failure ends the message `FAILED` with `COMPARISON_INVALID` and no comparison. The same holds when the model wrote
   statements and every one of them was left out for the shape of the answer (`UNKNOWN_AUTHOR`, `EMPTY_TEXT`): that is a
   failed answer, tried once more and then reported with the reasons, and not an `INCOMPLETE` comparison. `INCOMPLETE`
   is for statements left out for their evidence (`NO_OWN_CITATION`).
   The schema of the request names the authors by key: the `author` property of `schemas/compare.json` is marked
   `x-enum-from` and `PromptCall.schemaEnums` supplies the keys of this request (`model/internal/OutputSchemas`), so the
   vendor can only write `A1`, `A2`, ... and the logged request shows the enum. The real model, given a schema that allowed any
   string, wrote the author's name instead of the key; `CompareResultValidator` still finds an author by key or by its
   exact name (accents and case aside, not when two authors share a name), as a defence for a vendor that does not enforce
   the enum (`fixtures/compare/real-answer-authors-by-name.json` is that answer, taken from the call log).
4. Rule checks (`CompareResultValidator`), no model: a label of another author is removed from the item; an item left with
   no label of its own is dropped (`NO_OWN_CITATION`), never moved to the author whose passage it cites; an item without text is
   `EMPTY_TEXT` and one for an author that is none of the comparison is `UNKNOWN_AUTHOR`, whose `detail` says what the
   model wrote (`NO_OWN_CITATION` says which labels are no passage of the question); at most 5 items per author and
   category (`OVER_LIMIT`); a text that repeats another item of the same author and category is dropped (`DUPLICATE`); a
   proposal must name two existing items of two different authors (otherwise counted in `checks.disagreementsMalformed`), at most 6 proposals are kept.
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
   passages), so another feature can judge a pair the same way. **What the decision reads:** a statement at most 800
   characters; at most 3 passages per statement (`PositionStances.MAX_PASSAGES`), each cut to 1,500 characters
   (`PASSAGE_CHARS`). When an item cites more than three, `CompareService.bestFirst` puts first the passages that share
   most words (four letters or more, folded) with the statement, ties in the order the item cites them, so the three are the
   best-supporting ones and not the first three by label. The call is logged in the model call log with purpose
   `answer.stance`, prompt `knowledge/position-stance`, the message id, and the generation call as its parent (the claim
   check is `answer.support-check`, the repair `answer.repair`).
7. The comparison is rendered to text (`ComparisonText`) as the message content, with one `[Pn]` marker per cited
   passage after each item; the markers become the message's citations by the ordinary parser, and each item records the
   ordinals of its citations. The text is sent as one `Delta`.

## Storage and what `content` is

`message.structured` holds the `Comparison` JSON; `ConversationStore` reads it tolerantly: a document this version cannot
read gives `comparison = null` and `comparisonProblem = "UNREADABLE"` (the message, its text and its citations are still
served; a warning with the message id and the exception type is logged once, never the document). The UI shows a note.

`message.content` is the rendering of the structure for every reader that knows nothing of it: the history a follow-up
question sees, the search of conversations and its snippet, the conversation title. It holds the topic, the relation note,
a heading with the name of each voice and one line per statement (the term of a definition first), in the language of
the answer, with `[Pn]` markers; the categories are not written (the structure holds them), nor are the lists of
authors without passages or not compared. A statement that stayed `UNSUPPORTED` is prefixed
"(⚠ not supported by its passage)". The only fixed English words are that prefix and the sentences of the outcomes without
a comparison (`NOTHING_FOUND`, `INCOMPLETE`), so a search snippet of a comparison shows statements and a non-English
comparison has no English headings in it. A follow-up sees the text without citation markers (`CitationMarkerParser.claim`),
so the labels of the old answer are not mistaken for the labels of the new passages. The unsupported notice is therefore
part of what the follow-up reads.

The message tree is unchanged: asking the same question again as `ANSWER` creates a sibling answer; the COMPARE answer
keeps its comparison and citations, and a message with another intent has `comparison = null`. The snapshot records the
prompt versions of `answer/compare`, `answer/repair-comparison` (strict) and `knowledge/position-stance`.

## Grounding modes

COMPARE is **library-bound in every mode**, which is narrower than the table of
[answering-and-grounding.md](answering-and-grounding.md#grounding-modes) promises for `LIBRARY_FIRST` and `GENERAL`: the
prompt tells the model never to use general knowledge, and an item without a label of its own author is dropped by rule in
every mode, so a comparison contains no general-knowledge statement and no `<gk>` span. The grounding block is still given
to the prompt (the mode is recorded), but what it says about general knowledge is overridden. The reason: a comparison
states what an author holds; a statement from general knowledge cannot be attributed to the author's book. In
`LIBRARY_FIRST` and `GENERAL` no claim check runs (`checks.claimCheck = SKIPPED`, items `NOT_CHECKED`); the stance check
still runs on those unchecked statements, so a confirmed disagreement there rests on the stance decision alone, and the view
says so beside the disagreements. The relevance filter's default of the mode applies as for other intents.

## Language

`answerLanguage` is passed to the prompt as for other intents, so topic, relation note, item texts and summaries follow
the language of the question; field names and enum values stay in English.

## Limits to know

- An item with several sentences gets its markers after the last sentence, and the claim check judges the item as a whole.
- The passage text given to the model is cut to the characters the excerpt settings allow.
- A voice shown without statements and one without passages are different: the first had passages whose statements did not
  keep their citations (`droppedItems` lists them), the second had no passage.

## Stub keywords

`CompareStubs` (question words): `CROSSCITE`, `ONLYFOREIGN`, `AUTHORNAMES` (authors written as names, which the schema of the request refuses),
`BADAUTHOR` (an author that is not in the comparison), `NOSTATEMENTS` (every statement of the second author cites only
the first author's passage), `OVERLIMIT`, `UNSUPPORTED` (with the repair stub's `KEEPME`, `REMOVEITEM`, `REPAIRFAIL`,
`REPAIRBAD`), `DIFFERENTTOPICS`, `BADREF`, `SAMEAUTHOR`, `MANYDISAGREE`, `BADJSON`, `BADJSONONCE`, `TRUNCATE`;
`StanceStubs`: `AGREEING`, `ALTERNATIVE`, `UNRELATED`, `UNSURE`, `STANCEFAIL`. They live only in the stub beans.
