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
- Migration `V117_1__conversation_history.sql` (`conversation.title_source`, trigram indexes for the search).
- Prompt `prompts/conversation/title.md`.
- Tests: `MessageTreeTest`, `BranchIT`, `RegenerateWithDifferentRetrievalIT`, `FollowUpRespectsScopeIT`,
  `ConversationHistoryApiIT` (shared setup in `AbstractTreeIT`).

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
  shows the path the owner left. It moves to the new answer when an answer ends (whatever its status) and when the owner
  picks another path.
- **Picking a path** (`PUT /api/conversations/{id}/active-leaf {messageId}`, `ConversationService.selectPath`): any message
  of the conversation; the leaf becomes `MessageTree.leafUnder(messageId)`: the message itself when nothing follows it, else
  the newest child at every fork below it. So choosing a sibling branch brings back where that branch last ended. No
  per-fork choice is stored: the newest child is the rule (trade-off: a deeper choice made inside a branch that is not its
  newest is not remembered once the owner leaves the branch).
- **What the model sees**: the earlier turns are the path from the root to the parent of the question
  (`AnswerComposer.history`, at most the last six complete messages), never another branch and never what follows. A
  regeneration sees the path to its question, the same turns the first answer saw.
- **Scope**: every question and every regeneration resolves a scope when it is asked. A question uses the conversation's
  scope as it is then; changing the conversation's scope affects later questions only and never an earlier snapshot. A
  regeneration keeps the scope its answer had unless the request changes it.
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
  current settings), changed by the request's `settings` with the same part-by-part merge as asking. What the request
  leaves out stays as that answer had it, so two versions differ only in what the owner changed, and the conversation's
  own settings never change. The retrieval settings are replaced as a whole when sent.
- **Stored and shown**: the new answer has its own snapshot (effective retrieval settings, grounding, model requested and
  applied, scope resolved now, prompt versions, search query) plus `settings` (the input) and `regeneratedFrom` (the id of
  the answer it was made from). Its own passages, citations, `llm_call` rows and trace are stored under its id. The original
  keeps everything it had, so versions are compared by reading both snapshots.
- A follow-up question's search query is condensed again from the same earlier turns, unless the retrieval settings turn
  rewriting off (`rewriteQuery` false: the typed question is searched, no condense call).

## The list

`GET /api/conversations?q=&order=`: at most 200. `q` keeps the conversations whose title, or any question or answer of any
branch, contains the text (case-insensitive; `%` and `_` are ordinary characters; trigram indexes on `conversation.title`
and `message.content` serve the `ILIKE`); with `q` each item has `snippet`, the part of the first message that holds the
text. `order`: `RECENT` (`updated_at`, the default; asking and regenerating move a conversation up, picking a path does
not), `CREATED`, `TITLE`. Each item carries `lastQuestion` (the newest question of any branch). Rename is
`PATCH /api/conversations/{id}` with a title; deletion removes the whole tree (cascade).

## Titles

`conversation.title_source` is `QUESTION` (the first question, cut at a word, set when it is asked), `GENERATED` or `OWNER`.
After the first complete answer of a conversation (`ConversationTitler`, after the answer's last event, one generation call
`conversation/title` with the question and the start of the answer, logged against that answer) the title becomes the
generated one, only while the source is still `QUESTION`: a rename wins, also one made while the answer was written. A
failing call leaves the title from the question. Only the first complete answer titles a conversation (the count of
complete answers must be exactly one), so a conversation that existed before titles were generated is never renamed.
