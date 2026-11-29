# Conversations and messages

A conversation is a tree of messages with settings. A question is a `USER` message; its answer is an `ASSISTANT` message
whose parent it is. Module `conversation` (depends on `shared`, `catalog`, `processing`, `retrieval`, `model`,
`knowledge`).

## Code locations

- Public API (`conversation/`): `ConversationService` (create, list, read, change, delete, citation lookup),
  `AnswerService` (ask), value types `Conversation`, `ConversationSettings`, `ModelSelection`, `GroundingMode`, `Intent`,
  `Message`, `MessageSnapshot`, `AnswerReport`, `Citation`, `CitationGap`, `UnsupportedClaim`, `PassageView`, the events
  `AnswerEvent`, `ClientDisconnectedException`.
- `conversation/internal/`: `ConversationStore` (all SQL), `ModelSelections` (catalog check and what a call is made
  with), `AnswerComposer` and the answer-reading classes described in [answering-and-grounding.md](answering-and-grounding.md)
  and [citations.md](citations.md).
- `conversation/web/`: `ConversationController`, `AnswerController` (server-sent events), `RequestBodyProblems`.
- Migration `V116_2__conversations.sql` (tables `conversation`, `message`, `message_passage`, `citation`);
  `V116_1__book_excerpt_policy.sql` adds `book.excerpt_policy`.
- Tests: `AskQuestionIT`, `ConversationApiIT`, `ScopeAndModeIndependenceIT`, `UnsupportedTemperatureIT`.

## Settings

`ConversationSettings` (JSON, version 1) = scope x grounding x model x retrieval, the four chosen independently:

| Part | Type | Default |
|---|---|---|
| `scope` | `retrieval/ScopeDocument` ([scopes](../retrieval/scopes.md)) | the whole library |
| `grounding` | `GroundingMode`: `STRICT_LIBRARY`, `LIBRARY_FIRST`, `GENERAL` | `STRICT_LIBRARY` |
| `model` | `ModelSelection(vendor, model, effort, temperature)` | all null: the model of the prompt file |
| `retrieval` | `RetrievalSettings` ([passage-retrieval.md](../retrieval/passage-retrieval.md)) | its defaults |
| `relevanceFilter` | `Boolean`, null: on in `STRICT_LIBRARY`, off otherwise | null |

Rules:

- Settings are stored normalised (`ConversationService.normalise`): defaults written out, the model checked against the
  catalog, a section scope anchored to the current tree so it carries its locator (the rule of
  [scopes.md](../retrieval/scopes.md#storing-a-scope)). A conversation never holds settings a question could not be asked with.
- A question may carry settings; they are merged over the conversation's, win for that question, and become the
  conversation's. Changing the scope therefore applies to later questions only; earlier answers keep their snapshot.
- `ModelSelection` names both vendor and model or neither (`MODEL_SELECTION_INVALID`); a named model must be a listed
  generation model (`MODEL_NOT_IN_CATALOG`); temperature is 0 to 2 (`TEMPERATURE_INVALID`). Effort and temperature are
  never rejected for a model that does not support them: they are recorded as ignored (below).
- Invalid parts inside a request body report their own code (`SCOPE_INVALID`, `RETRIEVAL_SETTINGS_INVALID`,
  `CONVERSATION_SETTINGS_INVALID`, `MODEL_SELECTION_INVALID`) through `RequestBodyProblems`.

## Message tree

`message(id, conversation_id, parent_id, role, intent, intent_source, content, unsupported_claims, settings_snapshot,
report, status, error_code, error_message, trace_id, ...)`. Ids are UUIDv7, so id order is creation order.

- `parent_id` is the question a message answers, or for a question the message it follows. A question without
  `parentId` follows the conversation's `active_leaf_message_id` (the root when the conversation is empty); an unknown
  `parentId` is `PARENT_NOT_FOUND`. `conversation.active_leaf_message_id` moves to the answer when it ends, whatever its
  status. Branching and regeneration use these two fields; the API returns the whole tree (`GET /api/conversations/{id}`,
  oldest first) and the reader follows `parentId` from the active leaf.
- `intent` is on the question; `intent_source` is `USER` (the only value written).
- `status`: `STREAMING` (being written), `COMPLETE`, `FAILED` (`error_code`, `error_message`, the text written so far is
  kept), `CANCELLED` (the reader went away). At startup `InterruptedAnswers` fails every message still `STREAMING`
  (`INTERRUPTED`).
- `content` of an answer is the model's text after unknown labels were dropped: Markdown with `[P3]` markers and
  `<gk>...</gk>` spans. The n-th marker is citation n ([citations.md](citations.md)).
- `trace_id` is the trace of every model call of the question; `llm_call.message_id` is the answer message and
  `llm_call.conversation_id` the conversation ([llm-call-log.md](../model/llm-call-log.md)).

## The snapshot (`settings_snapshot`, `MessageSnapshot` version 1)

Frozen when the question is asked; later changes of the conversation never alter it:

- `scope`: the scope as stored plus what it meant at that moment (books consulted with titles and authors, books left out
  with the reason, section span, collection, embedding space). This is "scope resolved to concrete books"; at most 200
  books are listed (the count is always exact).
- `grounding`, `intent`, the effective `retrieval` settings (relevance filter applied), `promptVersions` of every prompt
  and decision file the question uses.
- `model`: vendor and model asked (the prompt's own when the selection names none), effort and temperature asked, what
  was applied, `ignored` (a temperature the model does not support, an effort level moved to the nearest supported one),
  `willAnswer` (vendor/model after substitution).
- `answer` (filled when the generation finished): the `llm_call` id, vendor, model, the id the vendor reports, prompt
  version.

Capabilities are those of the requested catalog model, so "unsupported temperature recorded as ignored" holds under the
stub profile as well (where the call itself is answered by the stub).

## `message_passage`

One row per labelled passage (`P1`...) the model was given: label, rank, chunk id (no foreign key), book id, score and the
whole `FoundPassage` as JSON (text included). A snapshot, because chunks are replaced when a book is processed again.
`GET /api/conversations/{id}` returns the passages without their text.

## HTTP

| Endpoint | Behaviour |
|---|---|
| `POST /api/conversations` | `{title?, settings?}`, 201; settings checked as above |
| `GET /api/conversations` | at most 200, most recently used first, with question count, grounding and scope kind |
| `GET /api/conversations/{id}` | the conversation and every message with its citations and passages; 404 `CONVERSATION_NOT_FOUND` |
| `PATCH /api/conversations/{id}` | rename and/or merge settings |
| `DELETE /api/conversations/{id}` | removes messages, passages and citations (cascade) |
| `POST /api/conversations/{id}/messages` | asks; see [answering-and-grounding.md](answering-and-grounding.md) |
| `GET /api/citations/{id}` | one citation ([citations.md](citations.md)) |
