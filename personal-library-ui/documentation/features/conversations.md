# Conversations

Pages `/conversations` (list, sidebar "Conversations") and `/conversations/:conversationId`; `/conversations/new` is the
same page for a conversation that has not been created. The library page can open it with a scope
(`/conversations/new?books=<id>&books=<id>`, also `?book=`, `?section=` and `?collection=`, read by `scopeFromParams`).
Code: `src/features/conversations/`. The service side is described in the service's conversation topic; citations are in
[citations.md](citations.md).

## Code locations

- `routes.tsx` - the feature (routes and the sidebar entry).
- `ConversationsPage.tsx` - the list: a search box (debounced; the service searches titles and the questions and answers of
  every branch and returns a snippet of the first match), an order (last used, newest, title), per row the title (the way
  to reopen it), the newest question or the matching snippet, number of questions, grounding, scope kind, last activity,
  rename (inline), delete (the confirmation says the links to the conversation's citations stop working with it) and "New
  conversation". A line says when the service lists only the first 200 (`more`); a failed rename or delete is explained in
  words (`problemText`: refused, no longer there, service not reached), not dropped.
- `ConversationPage.tsx` - the view and the asking logic (see below). `AnswerCard.tsx` - question bubble and answer card
  (`AnswerView` is what a card shows, built from a stored message or from a streamed answer). `ReportInfo.tsx` - what the
  answer report and the settings snapshot say.
- `intents.ts` (the list of intents, what each needs, which scopes it fits) and `IntentSelector.tsx` (Auto and the intents with
  their inputs, used by the composer and the regeneration dialog); the intent line of an answer is `IntentLine` in `AnswerCard.tsx`.
- `Composer.tsx`, `composerSettings.ts` - the question box and its settings; `ComposerState` to `ConversationSettings`;
  `settingsChanges` turns the difference between the conversation's settings and the composer into requests.
- `useConversations.ts` - the queries (`useConversation`, `useConversationDefaults`) and the delete mutation.
- `ExcerptPolicyControl.tsx`, `bookPageSection.tsx` - "Excerpts in citations" on the book page (see [citations.md](citations.md)).
- `messagePath.ts` - `pathToLeaf`, the path of messages from the first question to a leaf; `siblingsOf` and
  `branchPosition`, the other versions of a message (same parent).
- `BranchSwitcher.tsx` ("2 / 3" with arrows), `RegenerateDialog.tsx` (and `regenerateSettings`, what it sends),
  `CompareAnswers.tsx` (two versions side by side), `settingsDiff.ts` (`retrievalLine`, `settingsDiff`).
- `sse.ts` - `createSseParser` / `parseSse`; `StreamedAnswer.ts` - `decodeFrame` and the reducer `reduceAnswer`;
  `askStream.ts` - the fetch that reads the stream.
- `answerMarkup.ts` - the answer text as a tree; `AnswerBody.tsx` - the tree as React; `CitationChip.tsx`,
  `citationText.ts` - chips and page texts.
- `fixtures.ts`, `testRender.tsx` - test data and render helpers.

## The view

The conversation is a tree (a question asked after an earlier answer is a new branch). The view shows one path:
`pathToLeaf(messages, conversation.activeLeafId)` follows `parentId` upwards from the leaf and returns the messages in
reading order. It is a small pure function: another leaf gives another path.

Per answer the card shows, in this order: the phase while it is written (Understanding the question, Searching,
Writing, Checking claims, Repairing), the text, an alert for a failed answer (code, message, the partial text stays
above) or a stopped one, the claims the check could not support (each marked "unsupported"), the query the passages
were searched with, and always-visible report alerts: no passage found, scope not usable, the passages kept only to give
the answer something to work with (`weakEvidence`), "Claim check incomplete" (`PARTIAL`: how many sentences were not
checked and why), "Support check UNAVAILABLE" with its reason (also when the repair or the second check could not be
made and the answer is kept as first written with its flags). "How this was answered" unfolds the rest: grounding, the
model that was chosen, the model that answered (`snapshot.answer.answeringModel`, else `model.willAnswer`), parameters
the model ignored (a temperature it does not support), the books consulted and those left out with the reason (same
words as the scope summary), books without evidence, passages used and dropped, "Relevance unavailable", "Reranker unavailable" (with the reason, when the reranker was asked for and could not run), the claim check
summary (a strict answer without a check says there was nothing to check; the other modes say the check is not run
there), the number of sentences that name no source, the search query, unknown markers that were removed, and the notes
of the report in words.

The search query comes from `snapshot.search` (stored answers) or from the `passages` event (while the answer is
written). A condensed follow-up shows "Searched for: ..."; a follow-up whose condensing failed shows "The question could
not be condensed (reason); searched as typed."; a question searched as typed shows nothing.

## Branches, versions and regeneration

The conversation is a tree, the view shows one path (above); the service remembers the path (`activeLeafId`), so a reload
or another visit shows the same one. In the path:

- A question or an answer that has siblings shows a `BranchSwitcher` ("2 / 3"). Questions with siblings are branches (other
  questions asked after the same answer, or other first questions), answers with siblings are versions of the answer to
  that question. The arrows call `PUT /api/conversations/{id}/active-leaf` with the sibling (`useSelectPath`); the service
  answers with the leaf below it (the newest end of that branch) and the conversation is read again. Switchers are
  disabled while an answer is written.
- "Branch from here" under an answer sets the branch (`Branch`, with a banner above the composer that can be dismissed): the
  next question is sent with `parentId` of that answer. "Edit and ask again" under a question puts its text back in the
  composer and branches after the answer before it (`atRoot` for the first question). The banner goes away when the
  question was asked.
- "Regenerate..." under an answer opens `RegenerateDialog`: top K, at most per book, neighbouring chunks, search mode, the
  rewrite switch, grounding, model, effort and temperature, prefilled from the answer's snapshot (`snapshot.retrieval`,
  `snapshot.settings.model`). `regenerateSettings` sends only the fields that differ (retrieval field by field: the service changes just those, so the
  rest stays as the answer had it; a new limit without a new per-book cap lets the service derive one; there is no scope: a
  regeneration cannot change it) to
  `POST /api/messages/{id}/regenerate` (`regenerateStream`, same stream as asking). While it is written the path is shown only
  up to the question (`Live.after`) and the new answer appears under it; afterwards the new version is the end of the path.
- With more than one version "Compare versions" shows two versions side by side (`CompareAnswers`), each with its
  retrieval line (top K, per-book cap, mode, neighbours, rewriting) and the list of what differs
  (`settingsDiff`: passages, per-book cap, mode, neighbours, rewriting, relevance filter, grounding, model, and for the
  scope the kind, the section, the collection and which books, not only how many).
  "How this was answered" of every answer also lists its retrieval settings.
- The title in the header has a rename button (`PATCH`; a title the owner typed is never replaced by a generated one). The
  service names the conversation after the first answer in the background, so the page looks again for the title a few
  seconds after that answer.
- **A regenerated branch keeps how it was made.** When the path holds an answer that was made again (`branchSettings`,
  the nearest one), the questions that follow are asked with that answer's settings. A line beside the composer says what
  differs from the conversation's defaults (`branchDifferences`), the composer's controls start from those settings, and what
  the owner changes there goes with that one question (`settings` in the ask) instead of to the conversation (`PATCH`).
- Switching branch can fail (a 409 while an answer is written, a 404, no connection): the reason is shown in the alert above
  the composer (`problemText`) and the path stays as it was.
- A failed answer, also one cut off by a restart, is on the path with its state; "Regenerate..." under it is the retry. A
  regeneration that fails does not take the path.

## Asking

`ConversationPage.send` runs one question (or a regeneration):

1. For `/conversations/new` it first creates the conversation (`POST /api/conversations` with the settings), then asks
   (`POST /api/conversations/{id}/messages` with `{text}` and `intentRequest(state)`: `{auto: true}` or `{intent, intentInputs}`). For a stored conversation it first sends the
   changes the owner made in the composer (`PATCH /api/conversations/{id}`, see below), then asks. The created id is
   kept, so a retry after a refusal asks in the same conversation instead of creating another. When the stream is over
   the stored conversation is fetched into the cache and the address is replaced by `/conversations/<id>`; the composer
   is the same instance before and after, so what the owner chose (also the intent) stays.
2. `askStream` posts with `Accept: text/event-stream` and reads `response.body` with a `TextDecoder` into the SSE
   parser. A refusal before the stream (problem+json: unknown conversation, empty question, invalid settings) is thrown
   as `ApiProblem` and shown above the composer; nothing was stored then, and the typed question goes back into the text
   field (`restore` of the composer). `ANSWER_IN_PROGRESS` (the conversation is still answering the previous question)
   is shown as that sentence. A network failure is `NETWORK_ERROR`, a break in the stream `STREAM_INTERRUPTED`.
3. Each frame is decoded (`decodeFrame`: unknown event names and non-JSON data are ignored) and folded into the
   `StreamedAnswer` with `reduceAnswer`: `message` ids, `status` phase, `passages` (kept for provisional chips),
   `delta` appends to the text, `citation` adds the citation made, `done` replaces text, citations, unsupported claims
   and report with the stored ones (the service may have removed or repaired sentences), `error` shows the failure and
   keeps the text (the partial text of the event when there is one). Comment frames (`:keep-alive`) the service sends
   during silent phases are not frames of the parser.
4. Stop aborts the fetch; closing the connection cancels the answer on the service. The card shows "Stopped" with what
   was written. Leaving the page does the same.
5. After the stream the conversation and the list are refetched and the live card is dropped; the stored message (with
   its final status) takes its place.

A conversation whose stored settings cannot be read (`CONVERSATION_SETTINGS_CORRUPT`) is shown as an error that says so,
with "Delete this conversation" and a link back to the list; it has no composer.

## Settings and what is sent

The composer holds `ComposerState` (scope, grounding, model key, effort, temperature, relevance choice, intent) and
`toSettings` makes the `ConversationSettings` it stands for. The controls show the conversation's settings, and changing
them is the owner's change of the conversation: before a question is asked, `settingsChanges` compares the stored
settings with the composer and `PATCH /api/conversations/{id}` carries only what differs. The change stays when the
answer fails, and a failed change stops the question (nothing is asked, the question goes back into the text field).
The question itself carries no settings, so the answer's snapshot records what the conversation had. A new
conversation is created with the settings of the composer.

The service merges settings part by part and a model selection field by field (naming a vendor and model replaces both;
effort and temperature replace each on its own), so a change names only what changed. A model that must lose a value
(back to the prompt's own model, no effort, no temperature) is first reset with an empty selection (`model: {}`) and
then set again to what stays; this is the second request `settingsChanges` returns.

- Scope: the reusable `ScopePicker` (see [passage-search.md](passage-search.md)); sending needs a complete scope. A
  stored section scope carries a locator that the comparison ignores.
- Grounding: strict library, library first, general, each with a one-line explanation. Strict is the default.
- Intent: `IntentSelector`, above the text field (not in the collapsible settings): Auto (the default; the service chooses from
  the question), Answer, Explain, Summarize, Translate and explain, Apply to a problem, Research. It is sent with the question
  (`auto` or `intent`), not as part of the conversation's settings. "Apply to a problem" shows a field for the problem and
  sending needs it; "Translate and explain" shows a language field whose placeholder is the language of the settings
  (`GET /api/settings`). Summarize is disabled, with the reason, unless the scope is one book or one chapter or section.
  The model of an Auto question starts as that of Answer (`modelIntent`).
- Model: "Prompt default (vendor/model)" or a generation model of `GET /api/models`. The default model is the one the
  service reports for the intent in `GET /api/conversation-defaults` (the model of the prompt file), and the capabilities
  of the default are those of its catalog entry; Explain can have another default than Answer.
- Effort: levels of the model's catalog entry; disabled with a note when the model has none. A level the new model does
  not offer is reset when the model changes.
- Temperature: disabled, with a tooltip and a note, when the model does not support it. It is then not sent either.
- Relevance filter: Default / On / Off. The default is what the service reports per grounding mode (on in strict
  grounding, off otherwise). The service keeps the stored value when the settings leave it null, so the default is sent
  as what it means for the grounding (`true` or `false`).
- Retrieval settings are not sent: the conversation's own stay.

## Intents on the page

- An answer card shows what the answer was made for from the stored message (`intent`, `intentSource`, `intentInputs`,
  snapshot `routing`), so a reopened conversation shows it too: a badge with the intent; for a routed one "Chosen from your
  question (92%)", or, when the choice was below the threshold or could not be made, that the question was answered directly
  and which intent was preferred; the problem of an Apply question and the language of an explanation. The question bubble
  names a non-default intent and marks a routed one. While an answer is written the statuses `ROUTING` and `RESEARCHING` are
  shown in words.
- A sentence an application answer marks as its own application (`<app>` span) is shown tinted with the badge "Applied to your
  problem: not from the book"; the claim check line of the report counts such sentences apart (`AnswerBody`, `answerMarkup`
  treat `<app>` like `<gk>`). The tags exist only in an Apply answer: while any other answer is written (`allowApplication` false)
  the tags of the draft are dropped (`withoutApplicationTags`), so no badge shows before the final text arrives.
- A summary of a whole book that was read from a selection of the stored section summaries (`report.summaryScope`) shows the alert
  "This summary reads N of the M stored summaries of the book's sections" (`report-summary-scope`); the answer itself makes no remark
  about it.
- A research answer that ran into a limit (`snapshot.research.stoppedAtLimit`) says "Research stopped at its limit" with the number of
  tool calls, also after reopening.
- A routed answer has "Ask with another intent...": it opens the regeneration dialog, which has the same selector (without
  Auto) and sends `intent` and `intentInputs` when they differ from the answer's. The result is a new version of the answer
  next to the first (the version switcher), which keeps its own intent.

## Answer text

`parseAnswer` reads the small Markdown subset the model is asked to write: paragraphs, `#` headings, bullet and numbered
lists, fenced code, and inside them `**bold**`, `*italic*`, `` `code` `` and the markers. No dependency and no HTML:
anything else stays text, and React escapes it.

- The service owns the positions of the markers. A finished answer shows a chip at a marker only when a citation's
  `markerStart` is the position of that marker in the content (`markerStarts` finds the positions in the raw content,
  UTF-16 units as the service counts them, markers inside code counted too) and its label is the marker's label. Any
  other marker is shown as plain text and never throws; a citation is never attached by its place in the list. A
  citation stored without a position (`markerStart` below 0) is matched by the number and the label of the marker.
- `<gk>...</gk>` spans are shown with a "General knowledge" label and a tinted background; the open state continues over
  paragraphs, as the service balances the tags over the whole answer.
- Sentences the report lists as `unsourced` (they state something and name no passage outside a general-knowledge span,
  library-first and general answers only) are shown with a dotted underline and a "source not stated" label.
  `parseAnswer` marks their ranges with private-use stand-ins before reading the text, after a leading heading or list
  mark.
- While the answer is written (`provisional`) the final citations do not exist, so a marker is matched by its label to
  the passages of the `passages` event and shown as an outlined chip with the label. `holdBackIncomplete` removes an
  incomplete tag or marker (`<g`, `</gk`, `[P1, P`) from the end of the streamed text so that it never flashes; the
  text is complete when the token is. `done` replaces the text and the chips become citation chips.

## Tests

`sse.test.ts` (chunk boundaries, line breaks, comment frames), `StreamedAnswer.test.tsx`, `messagePath.test.ts`,
`answerMarkup.test.ts` (including every cut point of a streamed text), `AnswerBody.test.tsx` (positions, divergent
citations, emoji before a marker, markers in code, unsourced sentences), `CitationChip.test.tsx`, `Composer.test.tsx`,
`composerSettings.test.ts` (what is sent to the conversation), `ReportInfo.test.tsx`, `ExcerptPolicyControl.test.tsx`,
`ConversationsPage.test.tsx` (also search, order, rename), `BranchSwitcher.test.tsx`, `RegenerateDialog.test.tsx`,
`IntentSelector.test.tsx` (the options, the inputs, the scopes an intent cannot be asked of), `AnswerIntent.test.tsx` (the intent line
and the routed marker), `ConversationTree.test.tsx` (switching and its failure, comparing, branching, editing, regenerating, the settings of a
  regenerated branch), `settingsDiff.test.ts` (also scope and branch differences), `messagePath.test.ts`,
`ConversationPage.test.tsx` (stored path, report, failed and stopped answers, asking with
a mocked stream, stop, refusal, 409, the PATCH before the question, the composer kept after the first question, the
search query, an unreadable conversation), `LibraryPage.test.tsx` (select books), `ScopePicker.test.tsx` (initial
scope). MSW serves the stream as a `ReadableStream` in small chunks (`sseResponse`). e2e: `e2e/ask.spec.ts`, `e2e/intents.spec.ts` (a summary of a chapter in Auto with its citations, reopening, asking again with another intent, an Apply question, the explanation language), `e2e/conversation-tree.spec.ts` (reopen after a reload, follow-up, branch, switch, regenerate,
compare, rename, search), and the end of `e2e/recreation/citation-link.spec.ts` (the conversation and its citation link after
the containers were recreated).
