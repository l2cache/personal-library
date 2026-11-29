# Conversations

Pages `/conversations` (list, sidebar "Conversations") and `/conversations/:conversationId`; `/conversations/new` is the
same page for a conversation that does not exist yet. The library page can open it with a scope
(`/conversations/new?books=<id>&books=<id>`, also `?book=`, `?section=` and `?collection=`, read by `scopeFromParams`).
Code: `src/features/conversations/`. The service side is described in the service's conversation topic; citations are in
[citations.md](citations.md).

## Code locations

- `routes.tsx` - the feature (routes and the sidebar entry).
- `ConversationsPage.tsx` - the list, most recent first as the service orders it: title, number of questions,
  grounding, scope kind, last activity, delete (with confirmation) and "New conversation".
- `ConversationPage.tsx` - the view and the asking logic (see below). `AnswerCard.tsx` - question bubble and answer card
  (`AnswerView` is what a card shows, built from a stored message or from a streamed answer). `ReportInfo.tsx` - what the
  answer report and the settings snapshot say.
- `Composer.tsx`, `composerSettings.ts` - the question box and its settings; `ComposerState` to `ConversationSettings`.
- `messagePath.ts` - `pathToLeaf`, the path of messages from the first question to a leaf.
- `sse.ts` - `createSseParser` / `parseSse`; `StreamedAnswer.ts` - `decodeFrame` and the reducer `reduceAnswer`;
  `askStream.ts` - the fetch that reads the stream.
- `answerMarkup.ts` - the answer text as a tree; `AnswerBody.tsx` - the tree as React; `CitationChip.tsx`,
  `citationText.ts` - chips and page texts.
- `fixtures.ts`, `testRender.tsx` - test data and render helpers.

## The view

The conversation is a tree (a question asked after an earlier answer is a new branch). The view shows one path:
`pathToLeaf(messages, conversation.activeLeafId)` follows `parentId` upwards from the leaf and returns the messages in
reading order. It is a small pure function so that a later branch switcher only passes another leaf.

Per answer the card shows, in this order: the phase while it is written (Searching, Writing, Checking claims, Repairing),
the text, an alert for a failed answer (code, message, the partial text stays above) or a stopped one, the claims the
check could not support (each marked "unsupported"), and always-visible report alerts: no passage found, scope not
usable, "Support check UNAVAILABLE" with its reason. "How this was answered" unfolds the rest: grounding, the model that
was chosen, the model that answered (`snapshot.answer.answeringModel`, else `model.willAnswer`), parameters the model
ignored (a temperature it does not support), the books consulted and those left out with the reason (same words as the
scope summary), books without evidence, passages used and dropped, "Relevance unavailable", the claim check summary,
unknown markers that were removed, and the notes of the report in words.

## Asking

`ConversationPage.send` runs one question:

1. For `/conversations/new` it first creates the conversation (`POST /api/conversations` with the settings), then asks
   (`POST /api/conversations/{id}/messages` with `{text, intent, settings}`). The created id is kept, so a retry after a
   refusal asks in the same conversation instead of creating another. When the stream is over the address is replaced
   by `/conversations/<id>`.
2. `askStream` posts with `Accept: text/event-stream` and reads `response.body` with a `TextDecoder` into the SSE
   parser. A refusal before the stream (problem+json: unknown conversation, empty question, invalid settings) is thrown
   as `ApiProblem` and shown above the composer; nothing was stored then. A network failure is `NETWORK_ERROR`, a break in
   the stream `STREAM_INTERRUPTED`.
3. Each frame is decoded (`decodeFrame`: unknown event names and non-JSON data are ignored) and folded into the
   `StreamedAnswer` with `reduceAnswer`: `message` ids, `status` phase, `passages` (kept for provisional chips),
   `delta` appends to the text, `citation` adds the citation made, `done` replaces text, citations, unsupported claims
   and report with the stored ones (the service may have removed or repaired sentences), `error` shows the failure and
   keeps the text (the partial text of the event when there is one).
4. Stop aborts the fetch; closing the connection cancels the answer on the service. The card shows "Stopped" with what
   was written. Leaving the page does the same.
5. After the stream the conversation and the list are refetched and the live card is dropped; the stored message (with
   its final status) takes its place.

## Settings and what is sent

The composer holds `ComposerState` (scope, grounding, model key, effort, temperature, relevance choice, intent) and
`toSettings` makes the `ConversationSettings` that go with every question. The service merges them into the
conversation's settings (a model selection replaces the stored one as a whole), so they become the conversation's.

- Scope: the reusable `ScopePicker` (see [passage-search.md](passage-search.md)); sending needs a complete scope.
- Grounding: strict library, library first, general, each with a one-line explanation. Strict is the default.
- Intent: Answer or Explain (sent as `intent`, not part of the settings).
- Model: "Prompt default (anthropic/claude-sonnet-5-5)" or a generation model of `GET /api/models`. The capabilities
  of the default are those of the catalog entry `anthropic/claude-sonnet-5-5`.
- Effort: levels of the model's catalog entry; disabled with a note when the model has none. A level the new model does
  not offer is reset when the model changes.
- Temperature: disabled, with a tooltip and a note, when the model does not support it. It is then not sent either.
- Relevance filter: Default / On / Off. Default is on in strict grounding and off otherwise. The service keeps the stored
  value when the settings leave it null, so the default is sent as what it means for the grounding (`true` or `false`).
- Retrieval settings are not sent: the conversation's own stay.

## Answer text

`parseAnswer` reads the small Markdown subset the model is asked to write: paragraphs, `#` headings, bullet and numbered
lists, fenced code, and inside them `**bold**`, `*italic*`, `` `code` `` and the markers. No dependency and no HTML:
anything else stays text, and React escapes it.

- The n-th `[Pn]` marker of the text, counted over the whole text in reading order (also inside code, as the service
  counts), is citation ordinal n. The label in the marker does not matter. A marker without a citation is shown as plain
  text and never throws.
- `<gk>...</gk>` spans are shown with a "General knowledge" label and a tinted background; the open state continues over
  paragraphs, as the service balances the tags over the whole answer.
- While the answer is written (`provisional`) the final numbering is not known (unknown markers will be dropped), so a
  marker is matched by its label to the passages of the `passages` event and shown as an outlined chip with the label.
  `done` replaces the text and the chips become citation chips. Groups such as `[P1, P2]` can appear in the text of a
  streaming answer; each label becomes its own marker, as in the stored text.

## Tests

`sse.test.ts` (chunk boundaries, line breaks), `StreamedAnswer.test.tsx`, `messagePath.test.ts`,
`answerMarkup.test.ts`, `AnswerBody.test.tsx`, `CitationChip.test.tsx`, `Composer.test.tsx`,
`ConversationsPage.test.tsx`, `ConversationPage.test.tsx` (stored path, report, failed and stopped answers, asking with
a mocked stream, stop, refusal), `LibraryPage.test.tsx` (select books), `ScopePicker.test.tsx` (initial scope). MSW
serves the stream as a `ReadableStream` in small chunks (`sseResponse`). e2e: `e2e/ask.spec.ts`.
