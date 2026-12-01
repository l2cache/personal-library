# Answering and grounding

How a question becomes a streamed, cited answer: the search query of a follow-up, retrieval, the relevance filter, the
three grounding modes, the claim check with its repair pass, and the events. `AnswerService` orchestrates;
`AnswerComposer` holds the parts that need no orchestration.

## Code locations

- `conversation/AnswerService` (`start` stores the question, `Pending.run` makes the answer, `ask` does both),
  `AnswerEvent`, `AnswerReport`.
- `conversation/internal/`: `AnswerComposer` (retrieval settings, labels, prompt variables, history, repair variables,
  sentences that name no source), `QueryCondenser` (the search query of a follow-up), `CitationMarkerParser` /
  `ParsedAnswer` / `Sentences` (reading the answer), `QuestionLanguage` (the language of the question, passed as data), `ClaimSupport`, `NonClaims` and `StrictModeCheck` (the claim check),
  `ModelSelections`, `Texts` (cutting text without splitting a character), `AnswerStubs` (offline answers).
- `conversation/web/AnswerController` (server-sent events).
- Prompt files in `src/main/resources/prompts/answer/`: `answer.md`, `explain.md`, `repair.md`, `condense-question.md`,
  `grounding-strict.md`, `grounding-library-first.md`, `grounding-general.md`, and the decisions `claim-support.md` and
  `passage-relevance.md`.
- Tests: `AskQuestionIT`, `ScopeAndModeIndependenceIT`, `StrictModeRepairIT`, `PassageRelevanceFilterIT`,
  `FollowUpCondensingIT`, `AnswerFinalityIT`, `AnswerRobustnessIT`, `ConversationConcurrencyIT`, `SseKeepAliveIT`,
  `CitationMarkerParserTest`, `StrictModeCheckTest`, `UnsourcedSentencesTest`, `TextsAndParserLimitsTest`.

## Flow of one question

1. `AnswerService.start` (request thread, before any stream; `regenerate` does the same for another answer to a stored
   question, see [history.md](history.md)): the question is stripped (`QUESTION_EMPTY`,
   `QUESTION_TOO_LONG` over 20,000 characters). One transaction locks the conversation row and then reads everything the
   question depends on: a conversation that is still answering is refused (`ANSWER_IN_PROGRESS`, 409), the parent is the
   given `parentId` (an answer: `PARENT_NOT_FOUND`, `PARENT_INVALID`), `atRoot` or the conversation's active leaf as it is now, the settings are the
   conversation's merged with the question's override and normalised, the model selection is applied, the scope is
   resolved **now**, and the question and an empty `STREAMING` answer are stored with the snapshot. Anything that is
   refused is refused here, so an HTTP client gets an ordinary error and no stream. Settings that cannot be read are
   `CONVERSATION_SETTINGS_CORRUPT` (500); the override of a question is stored in that answer's snapshot only and never
   changes the conversation.
2. `Pending.run` (worker thread): event `message`. A question asked in Auto is routed first (`status ROUTING`, see
   [intents.md](intents.md)); a summary or a research takes its passages from the summaries or from tool calls instead of
   steps 3 and 4.
3. Search query: the first question of a path, and any question when `retrieval.rewriteQuery` is false, is searched as
   typed and costs no call. A follow-up (the path has earlier
   complete messages) gets `status CONDENSING` and one generation call, `answer/condense-question`, from the earlier
   turns and the question, which returns a query that stands on its own. The call has no model selection of the
   conversation (it uses the prompt file's model), is logged against the answer and its trace, and its output is cleaned
   to one line of at most 500 characters. When the call fails or returns nothing, the typed question is the query and the
   snapshot says `FALLBACK` with the error code. The snapshot's `search` holds the typed question, the query used, how it
   came about and the call. A scope that cannot be used makes no call.
4. `status RETRIEVING`: `PassageRetriever.retrieve` with that query and the already resolved scope. The notes,
   `booksWithoutEvidence` and relevance report of the result go into the answer's `AnswerReport`.
5. Passages are labelled `P1`...`Pn` in retrieval order, stored (`message_passage`) and sent as event `passages` (without
   text) together with the search query.
6. `status GENERATING`: the prompt of the intent (`answer/answer` for `ANSWER`, `answer/explain` for `EXPLAIN`, and the
   files of the other intents, see [intents.md](intents.md)) is streamed through `GenerationGateway.stream`; every delta is an event `delta`. The prompt receives the question as typed, the
   earlier turns and, when the relevance filter judged no passage relevant, the evidence warning (below).
7. The text is read ([citations.md](citations.md)). Strict mode only: `status CHECKING`, the claim check, and when it flags
   sentences `status REPAIRING`, one repair call, `CHECKING` again.
8. Citations are built and stored, the answer is completed in one transaction (`COMPLETE`, the conversation's active leaf
   moves to it), then the events `citation` (one per marker) and `done` are sent.

No database transaction is open while a model is called. Calls use the context purposes `answer.condense`,
`answer.retrieve`, `answer.generate`, `answer.support-check`, `answer.repair`; all carry the answer's message id, the
conversation id and one trace id. The claim-support calls and the repair call have `parent_call_id` = the generation call;
the second claim-support call has the repair call as its parent.

## Failure, cancellation and finality

- A failure after the stream started (vendor unavailable, `SCOPE_UNUSABLE` in strict and library-first mode, ...) stores
  the answer as `FAILED` with the code, message and the text written so far, and sends event `error`. The question stays.
- Cancellation: the consumer of the events throws `ClientDisconnectedException` (the HTTP controller does when a send
  fails). The gateway logs the stream call as `CANCELLED`, the answer is stored as `CANCELLED` with its partial text.
- A stored answer is final. Ending an answer is an update that applies only while the message is `STREAMING`; an answer
  that is `COMPLETE` is never turned into `CANCELLED` or `FAILED`, whatever happens while its last events (`citation`,
  `done`) are sent, and a reader that is gone by then misses those events only.
- In `GENERAL` mode an unusable scope does not fail the answer: it proceeds without passages (`report.outcome =
  SCOPE_UNUSABLE`, the snapshot says why).
- Strict mode and no passage after retrieval (and the filter): no model call; the answer says that the selected sources
  contain nothing on the question, naming books that had no relevant passage (`support.status = SKIPPED`).

## Grounding modes

The mode decides the grounding block (`answer/grounding-*.md`, its text becomes the `grounding` variable of the answer
prompt), whether `<gk>` spans are kept, whether the claim check runs and the default of the relevance filter. The scope is
never changed by the mode.

| Mode | Contract | `<gk>` | Claim check | Relevance filter default |
|---|---|---|---|---|
| `STRICT_LIBRARY` | every substantive sentence cites a passage; when the sources do not answer, say what they establish and where the evidence ends | removed (the text stays an ordinary claim that is checked) | yes | on |
| `LIBRARY_FIRST` | the books lead; general knowledge only where they do not cover, wrapped in `<gk>` | kept | no | off |
| `GENERAL` | general knowledge leads, wrapped in `<gk>`; what is said about the books is attributed with labels | kept | no | off |

COMPARE is the one intent that is library-bound in every mode (no general-knowledge statement, no `<gk>`); see
[comparison.md](comparison.md#grounding-modes).

Paid calls per question: embedding of the query (1), relevance decision when on (1 request, at most 50 passages),
generation (1 streamed). A follow-up adds the condense call (1 generation, low effort, at most 300 output tokens). Strict
mode adds the claim-support decision (1 request, two questions per sentence, at most 120 sentences) and, when something is
flagged, repair (1 generation) and a second claim-support decision.

## Sentences that name no source

In `LIBRARY_FIRST` and `GENERAL` no claim check runs, so a sentence that states something (at least four words, not a
heading, a question or an introduction) with neither a marker nor a `<gk>` span would read as if the books said it.
`AnswerComposer.unsourced` finds them without a model call and `AnswerReport.unsourced` lists each with its position in the
stored text. A marker on a line of its own cites the sentence before it. The list is empty in strict mode, where the claim
check flags the same sentences as uncited.

## Relevance filter

The `RelevanceFilter` (decision `answer/passage-relevance`, yes-no per passage, memoised per question and passage text) is
wired per conversation: `ConversationSettings.relevanceFilter` null means on in strict mode and off otherwise;
`AnswerComposer.retrieval` builds the `RetrievalSettings.Relevance` with `enabled` from that, the conversation's
threshold, vendor and bounds, and `minKept` of at least 3, so the filter never leaves fewer than three passages (the most
probable ones are kept and marked `KEPT_ANYWAY`). When the decision cannot run the search is not failed: the result is
unfiltered and `report.relevance.applied` is false. `report.rerank` says whether the reranker ordered the passages (`applied`), and, when it was asked for and could not run, why (`reason`, with the note `RERANKER_UNAVAILABLE`): the answer then rests on the plain fused order ([../retrieval/passage-retrieval.md](../retrieval/passage-retrieval.md)). Passages the filter dropped are counted in `report.droppedPassages`.

When the filter ran and every passage that was kept is `KEPT_ANYWAY`, the evidence is weak: `report.weakEvidence` is true
and the prompts get the variable `weakEvidence`, which renders an evidence warning in `answer.md`, `explain.md` and
`repair.md`. The warning tells the model that none of the passages was judged to bear on the question, not to present them
as support, and to say what they establish and where the evidence ends.

## Claim check and repair (strict mode)

1. `ClaimSupport` puts the sentences of the answer (general-knowledge sentences, sentences without letters and uncited
   non-claims, see below, are skipped)
   to the decision `answer/claim-support`: state = the labelled passages (each cut so that all stay within about 24,000
   estimated tokens), questions `substantive` and `supported` per sentence (item key = sentence index), with the
   interactive retry profile. At most 120 sentences are put to it; the rest count as unchecked and the report says so.
1a. **Pre-filter `NonClaims`.** A sentence without a citation that is plainly not a claim about the subject is not put to the
   decision, so it is never flagged `UNCITED` and never triggers the paid repair: the filter is deliberately narrow and **when unsure the sentence goes to the model**: a Markdown heading of at
   most ten words without full stop or digits; a line that is only bold and opens with a heading word ("**What the passages
   say about DSLs**"); a lead-in of at most six words that opens with "Here", "Below", "The following" ... and ends with a
   colon; a question addressed to the reader ("you"/"your"); a remark on how the question was read that names the question or
   quotes the words ("I'm reading "the second one" as ...", "I take the question to mean ..."); a statement about the limits
   of the evidence with an unambiguous subject (the passages, the sources, the selected books ...), a negation and an
   evidence verb, with nothing asserted after it ("The passages don't say whether ..."). A sentence that goes on after such
   an opening (comma, semicolon, colon, parenthesis, dash, "and", "but", "which", "because" ...), a bare "If you ...",
   "Reading ...", "Understanding ...", "I assume ...", a Title Case line, a question not addressed to the reader and an
   ordinary negation about the subject ("The library does not support transactions.") are left to the model, and a sentence that cites a passage is always checked for support. The decision file
   (`answer/claim-support` question `substantive`) and the strict grounding prompt say the same in words, for what the
   pre-filter does not catch. Tests: `NonClaimsTest`, `StrictModeRepairIT`.
2. `StrictModeCheck.evaluate` combines the answers: not substantive is ignored; substantive without a citation is flagged
   `UNCITED`; substantive and cited but not accepted as supported is flagged `UNSUPPORTED` (with the probability); a
   sentence whose answers are refused or invalid is neither flagged nor passed: it is counted as unchecked.
3. When something is flagged, one repair call (`answer/repair`: draft, flagged sentences with their reasons, same passages
   and grounding) returns a complete corrected answer. It is never repeated.
4. The repaired answer is read and checked again. Sentences still flagged are stored in `message.unsupported_claims`
   (`UnsupportedClaim`) and shown as unsupported; they are never silently kept.
5. The text that was paid for is never dropped. When the repair call fails (any failure), or the check of the repaired
   answer cannot be made or fails, the answer as first written is kept with the sentences the first check flagged, and
   `report.support` says `UNAVAILABLE` with the reason and `repaired = false`. A check that cannot run at all (vendor
   unavailable, key rejected) leaves the answer as written with `UNAVAILABLE` and the reason. A prompt or decision file
   error (`PROMPT_*`) in the first check is not an outage and fails the answer.
6. `AnswerReport.Support` holds the status, the counts of checked, flagged and unchecked sentences, whether a repair pass
   was made, and a reason. Status: `CHECKED`, `PARTIAL` (some sentences could not be checked: more than the limit, or no
   usable verdict), `UNAVAILABLE`, `SKIPPED` (nothing to check: no sources).

### Application sentences (APPLY)

An answer that applies the books to the owner's problem has two kinds of sentences: what the books state (labelled, checked
against the passage as shown, exactly as above) and the application to the problem, which is the model's own reading and by
nature in no passage. Strict mode keeps the second kind honest by making it explicit instead of forbidding it:

- **Convention.** The `answer/apply` prompt (version 2) has the model wrap each application sentence in `<app>...</app>`, with
  no label. The tags are parsed like `<gk>` (`CitationMarkerParser`, one span open at a time, balanced, kept only where the intent
  is `APPLY`, removed elsewhere so that the text stays an ordinary claim) and are stored in the content, so the marking survives
  streaming, the repair pass, reopening and another version. `ParsedAnswer.AnswerSentence.applied()` says a sentence is
  entirely inside such a span.
- **Check.** A marked sentence is not put to the `substantive` question (so it is never `UNCITED` for being an application). It
  is put to a third question of `answer/claim-support` (version 4), `bookfact`: does it say what the books state, or state a
  fact about the subject matter? If not, it passes as an application and is counted in `report.support.applied` apart from the
  checked sentences. If so, it is an ordinary claim: no label means `UNCITED`, a label that does not support it means
  `UNSUPPORTED`. This is how a marked sentence is kept from smuggling in a statement about the books.
- **Limits.** `bookfact` is a model judgement; a statement about the book that is worded as advice to the owner ("use the test
  pyramid the book describes") can pass as an application. The marking is the model's: an application sentence it does not
  mark is checked as a claim and flagged, and the repair pass is told to keep the application and its tags. The UI shows a
  marked sentence as "Applied to your problem: not from the book".
- **Research stays fully cited.** The sentences of a `RESEARCH` answer that connect findings ("taken together ...") are
  statements about the books, not about a problem of the owner, so they carry the labels of the passages that show them
  (`answer/research` version 2) and are checked like any claim; a connection no passage shows is left out. Research has no
  application category.

### The repair pass keeps what the intent needs

`answer/repair` (version 3) is given, next to the passages, the question, the draft and the flagged sentences, a note on the kind
of answer (`AnswerComposer.repairNote`) and the data the first pass had: the problem of an application, the language of an
explanation, what a summary is of and the parts that could not be summarised, so that a repair keeps the answer about the
problem, in the language and about the scope. Tests: `ApplyIntentIT`, `TranslateExplainIT.theRepairKeepsTheLanguage`,
`SummaryIntentIT.theRepairOfASampledSummaryKeepsWhatIsSummarisedAndThatItIsASample`.

### What the first check flagged, and why

Read from the call log (the first checks of the owner's three latest answers: 9 of 21, 6 of 17 and 4 of 17 checked sentences
flagged, 19 of 55; earlier answers 18 of 52 with the same pattern). Four causes were found; the thresholds and the decision
wording were not among them and are unchanged.

1. **A label after a run of sentences** ("A. B. C [P4]"): the marker belongs to C only, A and B are correctly seen as
   uncited. This is the model's writing and the largest share of the earlier answers. The fix is at the source: the strict
   grounding file, `answer/answer` and `answer/explain` (version 4) and every intent prompt state that a label covers only the
   sentence it follows and give the example "write A [P4]. B [P4]., never A. B [P4].". A genuinely uncited claim is still
   flagged.
2. **The check was given less than the answer saw.** The answer is given each passage up to `AnswerComposer.PASSAGE_PROMPT_CHARS`
   (6,000 characters); the check cut each to 4,000. A true claim from the last part of a long passage was therefore flagged
   `UNSUPPORTED`, and stayed flagged after the repair pass (which cannot add support that the check does not see). These were
   most of the flags that remained after repair. `ClaimSupport.PASSAGE_CHARS` is now the same constant, and the state budget
   (`STATE_CHARS`, 90,000 characters, about 30,000 tokens) holds ten passages whole. When more passages than the budget holds
   are given, each is cut to its share and `report.support.reason` says how many were shortened, so a flag that may come from
   the cut is not presented as a finding about the book. The cut is shared out (`ClaimSupport.cap`): passages shorter than
   the cap stay whole and the longest ones share what is left, so nothing is cut while everything fits.

**The check judges a claim against exactly the text the answering model was shown for that label.** The text of a passage in
the variables of the answer is `AnswerComposer.Labelled.shownText()` (the passage's own text cut to `shownChars`), and the check
is given those variables. For every intent but research `shownChars` is `PASSAGE_PROMPT_CHARS`. The research tools show a
searched passage short (`ResearchTools.SEARCH_PASSAGE_CHARS`, 1,500) and a read passage up to `READ_PASSAGE_CHARS`; the label
keeps the longest text that was shown, so a passage that was only found by a search is checked against its short form, and a
claim that only the unread rest of it supports is flagged ([intents.md](intents.md#research)).
3. **An ellipsis ended a sentence.** `Sentences.split` took "..." or "…" followed by a space as a sentence end, so a quoted
   phrase such as "builder { ... } returns" became two fragments, each judged alone. An ellipsis followed by a character that
   is not a capital, a digit or a marker no longer ends the sentence; one followed by a capital, a digit, a marker, a quote or
   a dash, or at the end of a line, still does. The limit of the rule: a second claim that starts with a lower-case letter
   after an ellipsis ("The first claim is made... and the second claim follows.") stays in the same sentence and is judged as
   one (`ClaimCheckInputTest.ellipsisBoundaries` holds the cases).
4. **A sentence that refers to the one before it** ("The same call ...", "This is why ...") was judged alone. The decision
   (`answer/claim-support` version 3) now also receives the previous sentence of the same paragraph or list item as context; it
   states that the context is not cited for the sentence and does not support it: it is never evidence. The prompt carries
   that instruction and nothing else enforces it; the test only holds the shape (the neighbour is given as `context`, the
   sentence is judged with its own labels, and a decision of "not supported" for it is flagged although the neighbour is
   supported). Whether the model honours the instruction is measured on real answers.

Tests: `ClaimCheckInputTest` (the real first draft of an answer from the call log is `fixtures/claim-check/builder-dsl-first-draft.md`;
the passages are generated; `fixtures/claim-check/apply-first-draft.md` is the first draft of an application answer),
`ResearchToolLoopIT`, `StrictModeRepairIT`, `NonClaimsTest`. After a deploy the figure to read is the share of
answers whose `report.support.flagged` is non-zero on the first check (`report.support.repaired` true) and the flags left after
repair (`message.unsupported_claims`), per answer, over the next dozen questions; `report.support.reason` names the shortened
passages when there are any.

## Structured answers (COMPARE)

A comparison is not free text: the model returns JSON items, the strict-mode claim check judges each item against its own passages (`ClaimSupport.checkItems`), and the message text is rendered from the checked structure. The additional phase `VERIFYING` (stance check of proposed disagreements) follows `CHECKING`/`REPAIRING`. Details in [comparison.md](comparison.md).

## Events (`POST /api/conversations/{id}/messages`, `text/event-stream`)

Each event is `event: <name>` and a JSON `data:` line; the payloads are the `AnswerEvent` records named here:

| Event | Payload | Meaning |
|---|---|---|
| `message` | `AnswerEvent.Started` | the ids and the trace; always first |
| `status` | `AnswerEvent.Status` | the phase that starts: `CONDENSING`, `RETRIEVING`, `GENERATING`, `CHECKING`, `REPAIRING` |
| `passages` | `AnswerEvent.Passages` | the labelled passages (no text), the report so far and the search query |
| `delta` | `AnswerEvent.Delta` | text as the model writes it, markers and tags included |
| `citation` | `AnswerEvent.CitationMade` | one per valid marker, in order |
| `done` | `AnswerEvent.Done` | the final content (it differs from the streamed text after a repair or when unknown labels were dropped), citations, unsupported claims and report |
| `error` | `AnswerEvent.Failed` | code, message and the text written so far |

Request body: `{parentId?, text, intent?, settings?}`; `settings` override the conversation's for this answer only. The
OpenAPI document describes the stream through the schema `AnswerStream`.

While the answer is silent (the claim check and the repair pass take a while) the controller sends a comment frame,
`:keep-alive`, every 15 seconds (`pl.conversation.keep-alive-ms`), so that a proxy does not close an idle connection. A
comment frame is a line of its own between events and carries no data; clients ignore it. The UI proxy keeps the response
unbuffered.

## Stub vendor

`AnswerStubs` answers offline: one sentence "According to <title>, <first sentence of the passage> [P1]." for each of the
first two passages; strict mode without passages says the sources do not address the question; library-first adds a
`<gk>` sentence after the book sentences, general before them; a strict answer with weak evidence says that the passages
establish no answer. Words in the question switch behaviour for tests:

| Word | Effect |
|---|---|
| `UNSUPPORTED` | a cited sentence the stub decision does not accept |
| `UNCITED` | a claim without a citation |
| `UNMARKED` | a sentence that states something and names no source |
| `KEEPME` | the stub repair keeps the flagged sentence |
| `MARKERS` | a group `[P1, P2]` and a label that does not exist |
| `MANY` | 130 cited sentences (more than the claim check takes) |
| `SLOWCHECK` | a cited sentence the claim check takes half a second to judge |
| `REPAIRFAIL` | the repair call fails |
| `RECHECKFAIL` | the repaired answer holds a sentence whose check fails |
| `CONDENSEFAIL` | the condense call fails |
| `TITLEFAIL` | the title call fails (the title stays the one cut from the question) |
| `TITLEHOLD` | the title call waits while a test holds `StubTitleGate` closed (the answer must not wait for it) |
| `GENFAIL` | the answer call fails in general mode only (a question that completes in one mode and fails in another) |

The stub for `answer/condense-question` returns the owner's last earlier question followed by the new question. The stub
decision of `answer/claim-support` treats a sentence of at least four words as substantive and one containing
`UNSUPPORTED` as unsupported. See [../model/stub-vendor.md](../model/stub-vendor.md).

## How to add a grounding mode or an intent

1. Intent: see "How to add an intent" in [intents.md](intents.md).
2. Grounding mode: add the enum value with its prompt id, a grounding file and a stub responder for it, decide the
   claim-check and relevance defaults in `ConversationSettings.relevanceEnabled` and `AnswerService`.

## Pitfalls

- The prompt files declare their variables; a variable added to `answer/answer` must be added to `explain.md`, `repair.md`
  and `AnswerComposer.variables` / `repairVariables` together, or the call fails with `PROMPT_VARIABLES_MISMATCH`.
- Grounding files are prompt files (the contract test runs them) that are never called on their own.
- Citing is per sentence: a marker covers only the sentence it directly follows. A marker at the end of a bullet or paragraph
  leaves the sentences before it uncited, and the claim check flags them `UNCITED`. The strict grounding file, `answer/answer`
  and `answer/explain` say so, and the repair prompt is the safety net.
- The generation sees the question as typed and the history (at most the last six complete messages, answers without
  markers, each cut at a character boundary); only the search uses the condensed query.
- The relevance decision is memoised per question and passage text: two tests that ask the same question see one call.
