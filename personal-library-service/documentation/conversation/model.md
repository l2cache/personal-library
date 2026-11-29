# Conversations and messages

A conversation is a tree of messages with settings. A question is a `USER` message; its answer is an `ASSISTANT` message
whose parent it is. Module `conversation` (depends on `shared`, `catalog`, `processing`, `retrieval`, `model`,
`knowledge`).

## Code locations

- Public API (`conversation/`): `ConversationService` (create, list, read, change, delete, defaults, citation lookup),
  `AnswerService` (ask, regenerate), `MessageTree` ([history.md](history.md)), value types `Conversation`, `ConversationSettings`, `ConversationDefaults`, `ModelSelection`,
  `GroundingMode`, `Intent`, `Message`, `MessageSnapshot`, `AnswerReport`, `Citation`, `CitationGap`, `UnsupportedClaim`,
  `PassageView`, the events `AnswerEvent`, `ClientDisconnectedException`.
- `conversation/internal/`: `ConversationStore` (all SQL), `ModelSelections` (catalog check and what a call is made
  with), `AnswerComposer`, `QueryCondenser`, `ConversationTitler` and the answer-reading classes described in
  [answering-and-grounding.md](answering-and-grounding.md) and [citations.md](citations.md).
- `conversation/web/`: `ConversationController`, `AnswerController` (server-sent events), `RequestBodyProblems`.
- Migrations `V116_2__conversations.sql` (tables `conversation`, `message`, `message_passage`, `citation`),
  `V116_1__book_excerpt_policy.sql` (`book.excerpt_policy`), `V116_3__citation_marker_and_anchor.sql` and
  `V117_1__conversation_history.sql` (`conversation.title_source`, search indexes).
- Tests: `AskQuestionIT`, `ConversationApiIT`, `ConversationConcurrencyIT`, `ScopeAndModeIndependenceIT`,
  `UnsupportedTemperatureIT`, `ConversationSettingsTest`.

## Settings

`ConversationSettings` (JSON, version 1) = scope x grounding x model x retrieval, the four chosen independently:

| Part | Type | Default |
|---|---|---|
| `scope` | `retrieval/ScopeDocument` ([scopes](../retrieval/scopes.md)) | the whole library |
| `grounding` | `GroundingMode`: `STRICT_LIBRARY`, `LIBRARY_FIRST`, `GENERAL` | `STRICT_LIBRARY` |
| `model` | `ModelSelection` | all null: the model of the prompt file |
| `retrieval` | `RetrievalSettings` ([passage-retrieval.md](../retrieval/passage-retrieval.md)); its `rewriteQuery` turns the standalone search query of a follow-up on (default) or off | its defaults |
| `relevanceFilter` | `Boolean`, null: on in `STRICT_LIBRARY`, off otherwise | null |

Rules:

- Settings are stored normalised (`ConversationService.normalise`): defaults written out, the model checked against the
  catalog, a section scope anchored to the current tree so it carries its locator (the rule of
  [scopes.md](../retrieval/scopes.md#storing-a-scope)). A conversation never holds settings a question could not be asked with.
- **The conversation's settings change only through its update** (`PATCH /api/conversations/{id}`). A question may carry
  settings; they are merged over the conversation's for that question, are recorded in that answer's snapshot, and are
  gone afterwards: the next question starts from the conversation's own settings, and an answer that fails changes
  nothing.
- Settings merge part by part: a part that is left out (null) is kept. A model selection merges field by field: naming a
  vendor or a model replaces both together; effort and temperature replace each on its own. An empty selection (`model:
  {}`) is an explicit reset to the prompt file's model with no effort or temperature. So an override of one value does not
  ask the sender to repeat the others.
- `ModelSelection` names both vendor and model or neither (`MODEL_SELECTION_INVALID`); a named model must be a listed
  generation model (`MODEL_NOT_IN_CATALOG`); temperature is 0 to 2 (`TEMPERATURE_INVALID`). Effort and temperature are
  never rejected for a model that does not support them: they are recorded as ignored (below).
- Invalid parts inside a request body report their own code (`SCOPE_INVALID`, `RETRIEVAL_SETTINGS_INVALID`,
  `CONVERSATION_SETTINGS_INVALID`, `MODEL_SELECTION_INVALID`) through `RequestBodyProblems`.
- Stored settings are read or refused, never guessed: settings that cannot be parsed (a damaged scope, an unknown version)
  are `CONVERSATION_SETTINGS_CORRUPT` (500) for every call that needs them (reading the conversation, asking, changing it).
  Reading them as defaults would widen a damaged scope to the whole library. The list and the deletion do not read the
  settings, so a damaged conversation can still be seen and deleted.

`GET /api/conversation-defaults` (`ConversationDefaults`) says what a conversation falls back on in the running
application: the default grounding mode, whether the relevance filter runs in each mode, and the vendor and model each
intent answers with (the model of its prompt file).

## Message tree

The columns of `message` are in `V116_2__conversations.sql`. Ids are UUIDv7, so id order is creation order.

- `parent_id` is the question a message answers, or for a question the message it follows. A question without
  `parentId` follows the conversation's `active_leaf_message_id` (the root when the conversation is empty); an unknown
  `parentId` is `PARENT_NOT_FOUND`. `conversation.active_leaf_message_id` moves to the answer of a new question when the
  question is stored, and to a regeneration when it is complete (a failed one never takes it). The API returns the whole tree (`GET /api/conversations/{id}`, oldest first) and a reader follows `parentId` from
  the active leaf. Branches, regenerated versions of an answer, the active path and its rules are in
  [history.md](history.md).
- The answers of one conversation are made one at a time: asking, regenerating and choosing another path lock the
  conversation row, and while any answer of the conversation is `STREAMING` they are refused with `ANSWER_IN_PROGRESS`
  (409), whatever the branch. The parent is read after the lock, so two questions never follow the same message.
- `intent`, `intent_source` (`USER` or `ROUTED`) and `intent_inputs` (jsonb) are on the question (how it was first asked) and on
  each answer (the intent that version was made with); see [intents.md](intents.md).
- `status`: `STREAMING` (being written), `COMPLETE`, `FAILED` (`error_code`, `error_message`, the text written so far is
  kept), `CANCELLED` (the reader went away). A message ends only from `STREAMING`: once it is `COMPLETE`, `FAILED` or
  `CANCELLED` nothing changes it. At startup `InterruptedAnswers` fails every message still `STREAMING` (`INTERRUPTED`).
- `content` of an answer is the model's text after unknown labels were dropped: Markdown with `[P3]` markers and
  `<gk>...</gk>` spans. The n-th marker is citation n ([citations.md](citations.md)).
- `trace_id` is the trace of every model call of the question; `llm_call.message_id` is the answer message and
  `llm_call.conversation_id` the conversation ([llm-call-log.md](../model/llm-call-log.md)).

## The snapshot (`settings_snapshot`, `MessageSnapshot` version 1)

Frozen when the question is asked; later changes of the conversation never alter it. `MessageSnapshot` holds:

- `scope`: the scope as stored plus what it meant at that moment (books consulted with titles and authors, books left out
  with the reason, section span, collection, embedding space). This is "scope resolved to concrete books"; at most 200
  books are listed (the count is always exact).
- `grounding`, `intent`, the effective `retrieval` settings (relevance filter applied), `promptVersions` of every prompt
  and decision file the question uses (the condense prompt only for a follow-up).
- `model`: vendor and model asked (the prompt's own when the selection names none), effort and temperature asked, what
  was applied, `ignored` (a temperature the model does not support, an effort level moved to the nearest supported one),
  `willAnswer` (vendor/model after substitution).
- `search`: the question as typed, the query the passages were searched with, how it came about (`TYPED`, `CONDENSED`,
  `FALLBACK`) and the condense call ([answering-and-grounding.md](answering-and-grounding.md)).
- `answer` (filled when the generation finished): the `llm_call` id, vendor, model, the id the vendor reports, prompt
  version.
- `settings`: the `ConversationSettings` the question was asked with (the conversation's merged with the question's
  override, normalised, with the relevance filter written out as a value): the input a regeneration starts from, and what
  the follow-ups of a regenerated answer are asked with. Null in answers stored before it was kept.
- `regeneratedFrom`: the answer this one was made again from; null for an answer to a question as first asked.
- `intentSource` (`USER` or `ROUTED`), `intentInputs` (the problem, the language used) and `routing` (how Auto chose the intent:
  options, choice, probability, accepted, call id) for the intent *this answer* was made with ([intents.md](intents.md)).
- The content of an `APPLY` answer holds `<app>...</app>` spans; `report.support.applied` counts the marked sentences the check
  passed as applications.
- `research` (research answers only): tool calls, refused calls, the call budget and whether the answer stopped at a limit
  ([intents.md](intents.md#research)).

Capabilities are those of the requested catalog model, so "unsupported temperature recorded as ignored" holds under the
stub profile as well (where the call itself is answered by the stub).

## `message_passage`

One row per labelled passage (`P1`...) the model was given: label, rank, chunk id (no foreign key), book id, score and the
whole `FoundPassage` as JSON (text included, whatever the book's excerpt policy). A snapshot, because chunks are replaced
when a book is processed again. `GET /api/conversations/{id}` returns the passages without their text.

## HTTP

| Endpoint | Behaviour |
|---|---|
| `POST /api/conversations` | `{title?, settings?}`, 201; settings checked as above |
| `GET /api/conversations` | at most 200 (`more` when there are others), with question count, grounding, scope kind and the newest question; `q` searches, `order` sorts ([history.md](history.md#the-list)) |
| `PUT /api/conversations/{id}/active-leaf` | `{messageId}`: shows the path through that message ([history.md](history.md)) |
| `POST /api/messages/{id}/regenerate` | another answer to the question of that answer, streamed like a question; the settings change field by field and never the scope (`SCOPE_NOT_REGENERABLE`) ([history.md](history.md#regeneration)) |
| `GET /api/conversations/{id}` | the conversation and every message with its citations and passages; 404 `CONVERSATION_NOT_FOUND`; 500 `CONVERSATION_SETTINGS_CORRUPT` |
| `PATCH /api/conversations/{id}` | rename (the title is then the owner's) and/or merge settings |
| `DELETE /api/conversations/{id}` | removes messages, passages and citations (cascade); the links to its citations end with it |
| `GET /api/conversation-defaults` | what a conversation falls back on |
| `POST /api/conversations/{id}/messages` | asks (`text`, `intent` or `auto: true`, `intentInputs`, `settings`); see [answering-and-grounding.md](answering-and-grounding.md) and [intents.md](intents.md) |
| `GET /api/citations/{id}` | one citation ([citations.md](citations.md)) |
