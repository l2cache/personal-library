# Conversation history: reopening, branches, regeneration

How a conversation is reopened and continued as a tree: the active path, branches (another question after an earlier
answer), regeneration (another answer to the same question with other settings), the conversation list, titles. The
tables and the snapshot are in [model.md](model.md); how one answer is made is in
[answering-and-grounding.md](answering-and-grounding.md).

## Code locations

- `conversation/MessageTree` (pure: path, siblings, children, `leafUnder`), `ConversationService.selectPath` and `list`,
  `AnswerService.regenerate` and `AnswerService.Ask.atRoot`, `internal/ConversationTitler`, `internal/ConversationStore`
  (`list` with search and `Order`, `setGeneratedTitle`, `setActiveLeafQuietly`).
- HTTP: `web/ConversationController` (`GET /api/conversations?q&order`, `PUT /api/conversations/{id}/active-leaf`),
  `web/AnswerController` (`POST /api/messages/{id}/regenerate`).
- Migrations `V117_1__conversation_history.sql` (`conversation.title_source`, trigram indexes for the search) and
  `V117_2__existing_titles_are_kept.sql` (every title that exists is the owner's).
- Prompt `prompts/conversation/title.md`.
- Tests: `MessageTreeTest`, `BranchIT`, `RegenerateWithDifferentRetrievalIT`, `FollowUpRespectsScopeIT`,
  `ConversationHistoryApiIT`, `ConversationReviewIT` (titles, branch settings, field-wise regeneration, the active leaf,
  the list; shared setup in `AbstractTreeIT`).

## The tree

A question is a `USER` message whose parent is an answer (or nothing, at the root); an answer is an `ASSISTANT` message
whose parent is its question. `MessageTree` reads the messages of a conversation as that tree. Both forks are
"siblings" (`MessageTree.siblings`, oldest first):

| Fork | What it is | Made by |
|---|---|---|
| several questions after one answer (or several first questions) | a branch | asking with `parentId` of an answer that already has a follow-up, or with `atRoot` |
| several answers to one question | versions of an answer | `POST /api/messages/{id}/regenerate` |

Rules:

- **The active path** is `conversation.active_leaf_message_id`: the leaf the conversation shows, read from the leaf up
  to the root (`MessageTree.path`). It is stored, so a reopened conversation (also after the containers were recreated)
  shows the path the owner left. It moves when the owner picks another path and when an answer is made:
  - a **new question** puts its answer on the path as soon as the question is stored, so an answer that is being written is
    on the path (a page opened meanwhile shows it as being written), and one that failed or was cut off by a restart
    (`INTERRUPTED`, marked at startup) stays there with its state and the retry (Regenerate) beside it, never hidden beside
    the path;
  - a **regeneration** becomes the end of the path only when it is `COMPLETE`. A failed or stopped one is kept as a version
    but does not take the path, so the answer that was good is not hidden behind it.
- **Picking a path** (`PUT /api/conversations/{id}/active-leaf {messageId}`, `ConversationService.selectPath`): any message
  of the conversation; the leaf becomes `MessageTree.leafUnder(messageId)`: the message itself when nothing follows it, else
  the newest child at every fork below it. So choosing a sibling branch brings back where that branch last ended. No
  per-fork choice is stored: the newest child is the rule (trade-off: a deeper choice made inside a branch that is not its
  newest is not remembered once the owner leaves the branch).
- **What the model sees**: the earlier turns are the path from the root to the parent of the question
  (`AnswerComposer.history`, at most the last six complete messages), never another branch and never what follows. A
  regeneration sees the path to its question, the same turns the first answer saw.
- **Scope**: every question and every regeneration resolves a scope when it is asked. A question uses the conversation's
  scope as it is then (or its branch's, below); changing the conversation's scope affects later questions only and never an
  earlier snapshot. **A regeneration cannot change the scope**: another scope asks another question (it answers from other
  books), which is a new question on a branch or a new conversation, not another version of the same answer. A `scope` in
  the request is refused with `SCOPE_NOT_REGENERABLE` (400) and nothing is stored.
- **A branch keeps how it was asked.** The settings a question is asked with are the conversation's, except when the path to
  it holds an answer that was made again (a regeneration): then they are the settings of the nearest such answer
  (`MessageTree.branchSettings`, its `snapshot.settings`), over which the question's own `settings` come as before. So the
  follow-ups of a regenerated answer keep its grounding, model and retrieval, the conversation's own settings stay the
  defaults of every new first question and of the branches that were never regenerated, and a change of the conversation's
  settings still reaches them. (Trade-off against "the parent answer's settings, always": an ordinary answer's snapshot holds
  the settings of the moment it was made, so following the parent would make every change of the conversation's settings
  invisible to later questions on any existing path; only a regeneration is a deliberate choice of settings that should
  outlive the answer.) What one question overrides is for that question only; the next one on the branch is asked as the
  branch was. The UI says beside the composer what the next question on a regenerated branch is asked with when that differs
  from the conversation's defaults, and what the owner changes in the composer then goes with that question instead of to the
  conversation.
- A question follows an answer: a `parentId` that is a question is `PARENT_INVALID` (400); `parentId` and `atRoot`
  together are `PARENT_CONFLICT` (400); a message of another conversation is `PARENT_NOT_FOUND` (404).

## One answer at a time per conversation

Asking, regenerating and picking a path while any answer of the conversation is `STREAMING` is refused with
`ANSWER_IN_PROGRESS` (409). The rule is per conversation, not per branch, although branches exist: the conversation has one
active leaf and an answer moves it when it ends, so two answers writing at once would fight over it and the owner could
not tell which one the page follows. Parallel branches are not needed for one reader; the rule is one lock on the
conversation row (`ConversationStore.lock`) and costs no extra state.

## Regeneration

`AnswerService.regenerate(answerId, settings)`: the answer must be an `ASSISTANT` message (`MESSAGE_NOT_AN_ANSWER` 400,
`MESSAGE_NOT_FOUND` 404; a failed or stopped answer can be regenerated, which is the retry).

- A new `ASSISTANT` message under the same question; the question is not stored again, the original answer is untouched.
  It becomes the active leaf when it ends, so the owner sees the new version and can switch back to the old one.
- **Settings**: the base is the settings the answer was made with (`MessageSnapshot.settings`: the conversation's settings
  merged with that question's override, as normalised then; for an answer stored before that was kept, the conversation's
  current settings), changed by the request's `settings` (`RegenerateOverride`: grounding, model, retrieval, relevance
  filter; no scope). What the request leaves out stays as that answer had it, so two versions differ only in what the owner
  changed, and the conversation's own settings never change. **The retrieval settings change field by field**
  (`RetrievalPatch`; a field that is not sent, or null, is kept): `{"retrieval": {"limit": 2}}` changes the number of passages
  and nothing else. A new `limit` lowers a per-book minimum or maximum that would exceed it, so the result stays valid. The
  model changes part by part as when asking (naming a vendor or model replaces both, `{}` resets to the prompt's own).
- **The relevance filter** is written out in the snapshot's `settings` (`relevanceFilter` true or false): a conversation
  leaves it to the grounding mode (on in `STRICT_LIBRARY`), but an answer keeps the value it was made with. A regeneration in
  another grounding mode therefore keeps the filter as it was unless the owner sets it, so two versions never differ in more
  than what the owner changed; the compare view shows the filter among the differences when it does differ (also for
  answers stored before it was written out, where the derived default can have flipped).
- **Stored and shown**: the new answer has its own snapshot (effective retrieval settings, grounding, model requested and
  applied, scope resolved now, prompt versions, search query) plus `settings` (the input) and `regeneratedFrom` (the id of
  the answer it was made from). Its own passages, citations, `llm_call` rows and trace are stored under its id. The original
  keeps everything it had, so versions are compared by reading both snapshots.
- **Another intent**: `settings.intent` (with `settings.intentInputs`) makes the new version with that intent, as the owner's choice
  (`USER`); the answer it comes from and the question keep their own. Without it the version keeps the intent, source and inputs of the
  answer it is made from, also a routed one ([intents.md](intents.md#how-it-is-stored-the-message-tree)).
- A follow-up question's search query is condensed again from the same earlier turns, unless the retrieval settings turn
  rewriting off (`rewriteQuery` false: the typed question is searched, no condense call).
- A failed or stopped answer can be regenerated: that is the retry of a failed first attempt.

## The list

`GET /api/conversations?q=&order=`: at most 200, and `more` says when others match. `q` keeps the conversations whose title,
or any question or answer of any branch, contains the text (case-insensitive; `%` and `_` are ordinary characters; trigram
indexes on `conversation.title` and `message.content` serve the `ILIKE`). Answers are searched without their citation
markers (`[P1]`, `[P1, P3]`) and the answer tags (`<gk>`, `<app>`; one definition, `CitationMarkerParser.TAG_NAMES`), which are not words of the answer: a search for `P1` finds nothing because of
them. With `q` each item has `snippet`, the part of the first message that holds the text, cut around it in SQL (at most 200
characters, with the markers removed); `lastQuestion` is cut in SQL too. The UI shows a line when `more` is true. `order`: `RECENT` (`updated_at`, the default; asking and regenerating move a conversation up, picking a path does
not), `CREATED`, `TITLE`. Each item carries `lastQuestion` (the newest question of any branch). Rename is
`PATCH /api/conversations/{id}` with a title; deletion removes the whole tree (cascade). **Deleting a conversation also
ends the links to its citations**: a citation link (`/api/citations/{id}`, the reader link with its highlight) lives as long
as its conversation, and the delete confirmation says so.

## Titles

`conversation.title_source` is `QUESTION` (the first question, cut at a word, set when it is asked), `GENERATED` or `OWNER`.
A title given when the conversation is created, and any rename, is `OWNER`: only a title cut from the first question
(`QUESTION`) can be replaced by a generated one, so a title the owner typed is never overwritten.

After an answer that found passages (`ConversationTitler`) and while the source is still `QUESTION`, one generation call
`conversation/title` with the question and the start of the answer (logged against that answer) makes the title `GENERATED`.
It runs **after the answer is complete and its stream has ended, in a thread of its own**: the owner has the answer, the
stream and the composer are free, the conversation is not answering (so the next question is accepted at once), and a title
that is slow, fails or never comes affects nothing; it leaves the title from the question and the next answer tries again.
The UI looks for the new title a few seconds after the first answer. An answer without passages (nothing found, or a general
answer to an unusable scope) never titles the conversation. A rename made while the title is being made wins.

`V117_2__existing_titles_are_kept.sql` marks every conversation that existed when it ran as `OWNER`: the owner's database was
named before titles could be generated (the title was cut from the first question, or given through the API), and none of
those titles is ever replaced.
