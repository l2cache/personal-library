# Answering and grounding

How a question becomes a streamed, cited answer: retrieval, the relevance filter, the three grounding modes, the claim
check with its repair pass, and the events. `AnswerService` orchestrates; `AnswerComposer` holds the parts that need no
orchestration.

## Code locations

- `conversation/AnswerService` (`start` stores the question, `Pending.run` makes the answer, `ask` does both),
  `AnswerEvent`, `AnswerReport`.
- `conversation/internal/`: `AnswerComposer` (retrieval settings, labels, prompt variables, history, repair variables),
  `CitationMarkerParser` / `ParsedAnswer` / `Sentences` (reading the answer), `ClaimSupport` and `StrictModeCheck` (the
  claim check), `ModelSelections`, `AnswerStubs` (offline answers).
- `conversation/web/AnswerController` (server-sent events).
- Prompt files in `src/main/resources/prompts/answer/`: `answer.md`, `explain.md`, `repair.md`, `grounding-strict.md`,
  `grounding-library-first.md`, `grounding-general.md`, and the decisions `claim-support.md` and (Step 12)
  `passage-relevance.md`.
- Tests: `AskQuestionIT`, `ScopeAndModeIndependenceIT`, `StrictModeRepairIT`, `PassageRelevanceFilterIT`,
  `CitationMarkerParserTest`, `StrictModeCheckTest`.

## Flow of one question

1. `AnswerService.start` (request thread, before any stream): the question is stripped (`QUESTION_EMPTY`,
   `QUESTION_TOO_LONG` over 20,000 characters), the conversation and parent are found, the settings are merged and
   normalised, the model selection is applied, the scope is resolved **now**, and the question and an empty `STREAMING`
   answer are stored in one transaction together with the snapshot. Anything that is refused is refused here, so an HTTP
   client gets an ordinary error and no stream.
2. `Pending.run` (worker thread): events `message`, then `status RETRIEVING`.
3. Retrieval: `PassageRetriever.retrieve` with the question as the query and the already resolved scope. The question is
   searched as typed; the earlier turns reach only the model (history), not the search. The result's notes,
   `booksWithoutEvidence` and relevance report go into the answer's `AnswerReport`.
4. Passages are labelled `P1`...`Pn` in retrieval order, stored (`message_passage`) and sent as event `passages`
   (without text).
5. `status GENERATING`: the prompt `answer/answer` (intent `ANSWER`) or `answer/explain` (intent `EXPLAIN`) is streamed
   through `GenerationGateway.stream`; every delta is an event `delta`.
6. The text is read ([citations.md](citations.md)). Strict mode only: `status CHECKING`, the claim check, and when it flags
   sentences `status REPAIRING`, one repair call, `CHECKING` again.
7. Citations are built and stored, the answer is completed in one transaction (`COMPLETE`, the conversation's active leaf
   moves to it), then the events `citation` (one per marker) and `done` are sent.

No database transaction is open while a model is called. Calls use the context purposes `answer.retrieve`,
`answer.generate`, `answer.support-check`, `answer.repair`; all carry the answer's message id, the conversation id and
one trace id. The claim-support calls and the repair call have `parent_call_id` = the generation call; the second
claim-support call has the repair call as its parent.

## Failure and cancellation

- A failure after the stream started (vendor unavailable, `SCOPE_UNUSABLE` in strict and library-first mode, ...) stores
  the answer as `FAILED` with the code, message and the text written so far, and sends event `error`
  (`{answerId, code, message, partial}`). The question stays.
- Cancellation: the consumer of the events throws `ClientDisconnectedException` (the HTTP controller does when a send
  fails). The gateway logs the stream call as `CANCELLED`, the answer is stored as `CANCELLED` with its partial text.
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

Paid calls per question: embedding of the query (1), relevance decision when on (1 request, at most 50 passages),
generation (1 streamed). Strict mode adds the claim-support decision (1 request, two questions per sentence, at most 120
sentences) and, when something is flagged, repair (1 generation) and a second claim-support decision.

## Relevance filter

The Step 12 `RelevanceFilter` (decision `answer/passage-relevance`, yes-no per passage, memoised per question and passage
text) is wired per conversation: `ConversationSettings.relevanceFilter` null means on in strict mode and off otherwise;
`AnswerComposer.retrieval` builds the `RetrievalSettings.Relevance` with `enabled` from that, the conversation's
threshold, vendor and bounds, and `minKept` of at least 3, so the filter never leaves fewer than three passages (the most
probable ones are kept and marked `KEPT_ANYWAY`). When the decision cannot run the search is not failed: the result is
unfiltered and `report.relevance.applied` is false. Passages the filter dropped are counted in `report.droppedPassages`.

## Claim check and repair (strict mode)

1. `ClaimSupport` puts the sentences of the answer (at most 120; general-knowledge sentences and sentences without letters
   are skipped) to the decision `answer/claim-support`: state = the labelled passages (each cut so that all stay within
   about 24,000 estimated tokens), questions `substantive` and `supported` per sentence (item key = sentence index), with
   the interactive retry profile.
2. `StrictModeCheck.evaluate` combines the answers: not substantive is ignored; substantive without a citation is flagged
   `UNCITED`; substantive and cited but not accepted as supported is flagged `UNSUPPORTED` (with the probability); a
   sentence whose answers are refused or invalid is neither flagged nor passed: it is counted as unchecked.
3. When something is flagged, one repair call (`answer/repair`: draft, flagged sentences with their reasons, same passages
   and grounding) returns a complete corrected answer. It is never repeated.
4. The repaired answer is read and checked again. Sentences still flagged are stored in `message.unsupported_claims`
   (`UnsupportedClaim`: sentence, labels, reason, probability) and shown as unsupported; they are never silently kept.
   If the second check cannot run, the flagged sentences that are still in the repaired text are kept as flags.
5. A check that cannot run at all (vendor unavailable, key rejected) leaves the answer as written and says so:
   `report.support.status = UNAVAILABLE` with the reason. A prompt or decision file error (`PROMPT_*`) is not an outage and
   fails the answer.
6. `report.support`: `status` (`CHECKED`, `UNAVAILABLE`, `SKIPPED`), `checkedSentences`, `flaggedFirst`, `repaired`,
   `unchecked`, `reason`.

## Events (`POST /api/conversations/{id}/messages`, `text/event-stream`)

Each event is `event: <name>` and a JSON `data:` line; the payload types are `AnswerEvent` records:

| Event | Payload |
|---|---|
| `message` | `{conversationId, questionId, answerId, traceId}`; always first |
| `status` | `{phase}`: `RETRIEVING`, `GENERATING`, `CHECKING`, `REPAIRING` |
| `passages` | `{passages: PassageView[], report}` |
| `delta` | `{text}` as the model writes it, markers and tags included |
| `citation` | `{citation}`, one per valid marker, in order |
| `done` | `{answerId, content, citations, unsupportedClaims, report, status}`; `content` is final (differs from the streamed text after a repair or when unknown labels were dropped) |
| `error` | `{answerId, code, message, partial}` |

Request body: `{parentId?, text, intent?, settings?}`. The OpenAPI document describes the stream through the schema
`AnswerStream`. The UI proxy keeps the response unbuffered.

## Stub vendor

`AnswerStubs` answers offline: one sentence "According to <title>, <first sentence of the passage> [P1]." for each of the
first two passages; strict mode without passages says the sources do not address the question; library-first adds a
`<gk>` sentence after the book sentences, general before them. Words in the question switch behaviour for tests:
`UNSUPPORTED` (a cited sentence the stub decision does not accept), `UNCITED` (a claim without a citation), `KEEPME` (the
stub repair keeps the flagged sentence), `MARKERS` (a group `[P1, P2]` and an unknown label). The stub decision of
`answer/claim-support` treats a sentence of at least four words as substantive and one containing `UNSUPPORTED` as
unsupported. See [../model/stub-vendor.md](../model/stub-vendor.md).

## How to add a grounding mode or an intent

1. Intent: add the enum value in `Intent` (prompt id), the prompt file with the same variables as `answer/answer`, a
   `StubResponder` bean for it (the contract test requires one), and the UI option.
2. Grounding mode: add the enum value with its prompt id, a grounding file and a stub responder for it, decide the
   claim-check and relevance defaults in `ConversationSettings.relevanceEnabled` and `AnswerService`.

## Pitfalls

- The prompt files declare their variables; a variable added to `answer/answer` must be added to `explain.md` and
  `AnswerComposer.variables` together, or the call fails with `PROMPT_VARIABLES_MISMATCH`.
- Grounding files are prompt files (the contract test runs them) that are never called on their own.
- A follow-up question is searched as typed; only the generation sees the history (at most the last six complete
  messages, answers without markers).
