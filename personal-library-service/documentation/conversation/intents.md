# Intents and intent routing

What a question asks for: a direct answer, a plain-language explanation, a summary, an explanation in another language, the
application of the books to a problem, a research across the books, or a comparison of authors ([comparison.md](comparison.md)). The intent chooses the prompt file and where the
passages come from; the grounding mode and the scope are chosen independently of it. The rest of the flow (labels, claim
check, citations, events) is that of [answering-and-grounding.md](answering-and-grounding.md).

## Code locations

- `conversation/Intent` (the enum: prompt id, routing hint, which scopes fit, whether the passages come from a search),
  `IntentInputs` (the inputs an intent needs), `MessageSnapshot.Routing`, `RegenerateOverride` (intent and inputs).
- `conversation/AnswerService` (validation in `resolveInputs`, the routing step `Run.route`, the per-intent flows),
  `internal/IntentRouter` (the routing decision), `internal/SummaryReader` (what a summary question reads),
  `internal/ResearchTools` (the tools of a research), `internal/AnswerStubs` (offline answers of every intent).
- `system/UserSettingsService` and `GET/PUT /api/settings` (the explanation language).
- Prompts `prompts/answer/`: `answer`, `explain`, `summarize`, `translate-explain`, `apply`, `research` (generation,
  anthropic `claude-sonnet-5-5`) and the decision `route-intent` (choice, typesafe `jev-1.14.0`, `accept-at` 0.6).
- Tests: `IntentRoutingTest`, `SummaryIntentIT`, `RoutedIntentIT`, `TranslateExplainIT`, `ApplyIntentIT`,
  `ResearchToolLoopIT`, `UserSettingsApiIT`; UI `IntentSelector.test.tsx`, Playwright `intents.spec.ts`.

## The intents

| Intent | Passages | Input | Notes |
|---|---|---|---|
| `ANSWER` | search for the (condensed) question | none | the default of a question that names no intent |
| `EXPLAIN` | the same | none | plain language for a reader new to the subject |
| `SUMMARIZE` | the summaries and supporting chunks of the selected book or section | none | scope: one book or one section (`INTENT_SCOPE_UNSUPPORTED` otherwise) |
| `TRANSLATE_EXPLAIN` | search | `language` | the language of the settings when the question names none, else the language of the question |
| `APPLY` | search for the question and the problem | `problem` (required, at most 4,000 characters) | the books' statements and the application are kept apart in the prompt |
| `RESEARCH` | what the model's tool calls return | none | up to `AnswerService.RESEARCH_ROUNDS` (8) rounds and 24 tool calls; needs a usable scope |
| `COMPARE` | a quota of passages from each author's own books | none | scope with at least two authors (`INTENT_SCOPE_UNSUPPORTED` otherwise); structured result in `message.structured`; see [comparison.md](comparison.md) |

Auto offers COMPARE only when the resolved scope holds the books of at least two author units, counted over all the books the scope consults (`IntentRouter.options`, `catalog/AuthorUnits`); the other intents are options for every usable scope that fits them. The `route-intent` prompt (version 2) tells the model that a request to set several books or authors side by side is a comparison.

All of them are answered under the grounding mode of the question; in strict mode the claim check and the repair pass run
on the text with the passages that were labelled, exactly as for `ANSWER`.

### SUMMARIZE

A summary never talks about its own inputs. The prompts (`answer/summarize` version 6, `knowledge/summarize-section` and
`knowledge/summarize-book` version 2) forbid an opening such as "Using only the passages available", and
`shared/SummaryPreamble.strip` is the check behind them: a leading clause that opens with using, based on, drawing on,
working from, relying on, according to or from and names the passages, summaries, excerpts, sources, context, material,
information or evidence (with qualifiers such as "available" or "provided", ended by a comma, colon, semicolon or dash) is
dropped and the rest starts with a capital letter. It is applied to the final text of a `SUMMARIZE` answer (the `done` event
carries the stripped text; the streamed deltas may still show the clause), to every summary the stage stores and to every
stored summary when it is read (`SectionSummaries`), so summaries stored before the check carry no such opening either.
Tests: `SummaryPreambleTest`, `SummaryIntentIT` (the stub opens with the clause when the question holds `PREAMBLE`).

`SummaryReader` takes the stored summaries of the scope (`SectionSummaries.select`, see
[../knowledge/summaries.md](../knowledge/summaries.md)), at most 24 supporting chunks (one from each summary in turn, the
book's own first) and reads them through `PassageRetriever.readChunks`, which returns only chunks inside the resolved scope:
a summary of one chapter can cite that chapter only, whatever chunk ids a stored row names. The summaries themselves are
given to the model for orientation and are not citable. A part with no stored summary (a book without enough text, a stage
that has not run yet, a section the stage could not summarise) is read from a sample of its passages spread evenly over it (`readSpan`, at most 300 passages read, 24
given) and the prompt says that it is a sample. No search, no relevance filter. With stored summaries the prompt says that the summaries describe the whole part and the passages are their evidence; it speaks
of a sample only when the reading is one (no stored summary: `sampled`). The strict grounding block ends with "say where the
evidence ends", which made the model open a whole-book summary with a remark that the passages cover only parts of the book; in a
reading that is not a sample the prompt therefore repeats after the grounding block, last, that the grounding rules decide what may be
stated and not how much of the part is covered, and that no remark about coverage is made. Summaries stay non-citable: every statement
is still cited to a passage and checked against it (citing the summaries themselves would need a label that resolves to their
supporting chunks and a claim check against the summary text, which is not implemented). Parts inside the scope that the stage could not summarise
(`SectionSummaries.gaps`) add up to four passages of their own to the reading and are named to the prompt (`gaps`), which tells the
model that they are a sample. The titles of the part, of the gaps and the summaries are data in the user part of the prompt, inside
the boundary, never in the system text. When the book has more section summaries than one answer is given
(`SectionSummaries.MAX_SELECTED`), the chapters, then the leaf sections, are spread evenly over the book; the prompt says "N of M
summaries are shown" and tells the model not to describe the others and to make no remark about it, and `report.summaryScope`
(`shown`, `total`; the book's own summary is not counted) lets the UI tell the owner. The prompt does not claim that there are passages
for every summary: they are given for as many as fit.

### TRANSLATE_EXPLAIN

Every other intent is told the language of the question as data, as the prompt variable `answerLanguage` (rendered under the
grounding block; the repair prompt has it once): `QuestionLanguage` names the language without a model call, and only when it is sure. It reads the question without
quoted text and code spans. Latin script (at least 95% of the letters): common function words of English, German, French,
Spanish, Italian, Portuguese, Dutch, Polish, Czech, Turkish, Swedish, Danish and Norwegian (a word holding a letter only
Turkish, Polish or Czech uses counts for that language only beside a function word of it, so names alone never decide), at least three hits that make up at least a third of the words
(ordinary sentences are full of content words on no list, so the share only guards against a few stray words), and a clear
margin over the next language; close languages (Danish and Norwegian, Polish and Czech) abstain when no word tells them
apart. Other scripts are named by their own words, so an English title or phrase inside the question does not count:
Cyrillic by the function words of Russian, Ukrainian and Bulgarian (two hits among the Cyrillic words and a lead over the
next language), Greek by two Greek function words, Japanese (kana), Chinese (Han), Korean and Hebrew when the script is at
least half of the letters. A Cyrillic or Greek title inside an English sentence names nothing. In every other case it
abstains and the variable holds the plain rule "write in the language of the question's own words, ignoring quoted text,
titles, names, code, foreign phrases inside the question and the language of the passages (an English question gets an
English answer)": a wrong forced language is worse than the model's
own reading. An explanation names its language itself
(`language`); its repair says "Write the answer in <language>".

The language is the question's input, else the owner's setting, else absent (the prompt then says "the language of the
question"). It is validated (`UserSettingsService.normaliseLanguage`: at most 40 characters, letters, marks, digits, spaces,
hyphens, apostrophes and underscores; `LANGUAGE_INVALID`) because it is put into a prompt. The language that was used is
stored in the inputs of the question and the answer, so another version of the answer starts from it and a changed
setting never alters an answer already made.

### APPLY

The problem is stored with the question and shown with the answer. The answer marks its own application of the books to the
problem with `<app>...</app>` spans; they are checked as described in
[answering-and-grounding.md](answering-and-grounding.md#application-sentences-apply), and the repair pass is given the problem. The search query is the (condensed) question followed by
the first 400 characters of the problem. A relevance filter judges the passages against that query, so a problem that
shares no words with the books makes the filter strict; the problem is also given to the prompt in full.

### RESEARCH

The model gets three tools through `GenerationGateway.withTools`: `search_passages` (query, optional book handle),
`get_outline` (the books of the scope, then the sections of one book) and `read_passage` (one section by its handle).
Handles (`B1`, `S1`) are assigned by the tools of this answer only. The scope is enforced by the tools and again by the
retriever: a book handle that is not one of the consulted books, a section handle no outline of this answer showed, a
section outside a section scope, malformed arguments and a missing query give a result that starts `Error:` (the model reads
it; the answer goes on), and no passage outside the scope is ever returned. Every passage a tool returns is labelled
(`P1`, `P2`, ... in the order first returned; the same chunk keeps its label), stored in `message_passage`, and citable.

Bounds (`ResearchTools`): 24 tool calls per answer whatever the rounds (the call after the last gets an `Error:` result),
40 labelled passages, six passages per search and four per read, and 90,000 characters of passage text over all results
(`SHOWN_BUDGET_CHARS`, what the claim check holds without cutting). A search shows each passage up to 1,500 characters, a read
up to 6,000; a passage shown short and read later keeps its label and is shown longer. The claim check judges against the text
shown ([answering-and-grounding.md](answering-and-grounding.md)). The tool search runs without the relevance filter (the model
judges what it reads). The text arrives as one `delta` (a model with tools is not streamed); the status phases are `ROUTING`
(Auto only), `RESEARCHING`, `GENERATING`, then the usual ones.

The snapshot's `research` (`MessageSnapshot.Research`) records the tool calls, the refused ones, the call budget and
`stoppedAtLimit`: true when the call budget, the passage limit or the shown-text budget ran out, so the answer may rest on less
than was available; the UI says so, also after reopening. The vendor's own limit of rounds (`RESEARCH_ROUNDS`, 8) is not
visible to the tools and is not recorded.

## Routing (intent Auto)

A question asked with `auto: true` (and no intent) is stored first and routed while it is answered:

1. Status `ROUTING`. The decision `answer/route-intent` (a choice; `options-from` the intents the scope allows, each with
   its routing hint; the question is delimited untrusted text) is asked through the classification gateway with the
   interactive profile.
2. A choice at or above the threshold (0.6; `accept-at-by-vendor` for OpenAI) is the intent. Below it, `ANSWER` is used and
   the routing says so (`accepted: false`, the intent it preferred and its confidence). A decision that cannot be made
   (vendor failure, refusal) also gives `ANSWER`, with the reason in `routing.problem`; a bug in the decision file
   (`PROMPT_*`) fails the answer instead. A scope that cannot be used is not routed (the same `ANSWER`, with the reason).
3. For `APPLY` chosen this way the question text is the problem. The intent, source `ROUTED`, inputs, model and prompt
   versions of the chosen intent are written to the question, the answer and the answer's snapshot before the answer is
   written; the snapshot's `routing` holds the options, the choice, the probability, `accepted`, the problem and the call id.

The options are `IntentRouter.options(scopeKind)`: every intent that fits the scope (`Intent.fits`), so a summary is an
option only for one book or one section. Offering a new intent needs no change to the router.

## How it is stored (the message tree)

The intent is a property of an exchange, kept where the tree can show and reuse it:

- The **question** row has `intent`, `intent_source` (`USER`: the owner chose it; `ROUTED`: Auto chose it; null in rows
  from before intents) and `intent_inputs` (jsonb): what it was first asked with.
- Each **answer** row has the same three columns for the intent *that answer* was made with, and its snapshot repeats them
  (`intent`, `intentSource`, `intentInputs`, `routing`) with the prompt versions of that intent. Another version of an
  answer can therefore have another intent while it hangs under the same question.
- Reopening a conversation returns these fields with every message; the UI shows the intent, the routed marker and the
  problem or language from them.

**Asking again with another intent** is a regeneration (`POST /api/messages/{id}/regenerate`, body `settings.intent` and
`settings.intentInputs`): a new sibling answer under the same question, made with that intent (source `USER`), while the
first answer and the question keep theirs. The inputs of another intent do not carry over (`APPLY` asks again for its
problem: `INTENT_INPUT_MISSING`). A regeneration that names no intent keeps the intent, source and inputs of the answer it
is made from, a routed one included (it is not routed again). A follow-up question is a new exchange with its own intent
(Auto unless the owner chose one); the earlier turns reach the model as history whatever their intents were.

Trade-off: the intent is stored on both rows. One column on the question would have been enough for a tree without versions
of answers; with them the answer's own intent is the truth for that version, and the question's is "how it was first asked",
which is what *Edit and ask again* needs.

## HTTP

`POST /api/conversations/{id}/messages` takes `intent`, `intentInputs` and `auto` next to the text (see
[model.md](model.md)); the answer events are the same with the extra statuses above. Refusals before anything is stored
(400): `INTENT_INPUT_MISSING` (an `APPLY` without problem), `INTENT_INPUT_TOO_LONG`, `INTENT_SCOPE_UNSUPPORTED`,
`LANGUAGE_INVALID`. `GET/PUT /api/settings` reads and replaces the owner's settings (`language`; a blank value clears it).
`GET /api/conversation-defaults` lists the default model of every intent.

## Stub vendor

`AnswerStubs` answers each intent in the shape of `answer/answer` with a different lead ("In summary, according to ...",
"[<language>] In plain words, according to ...", "For the problem "<first six words>", according to ..."). The routing stub
chooses by words of the question: "summar" (`SUMMARIZE`), "translate", "apply" or "my problem", "research" or "investigate",
otherwise `ANSWER`; `ROUTELOW` gives a confidence below the threshold and `ROUTEFAIL` makes the decision refuse. The research
stub reads the outline of the first book, searches for the question and reads its first section; `RESEARCHOUT` makes it also
ask for a book and a section outside the scope, `RESEARCHLOOP` asks for the outline more often than the call budget allows.

## How to add an intent

1. Add the value to `Intent` with its prompt id, its routing hint (one sentence the routing decision shows) and, if it
   cannot be asked of every scope, `fits`.
2. Add the prompt file (`prompts/answer/<name>.md`) with the variables of `answer/answer` plus what the intent needs, and a
   `StubResponder` bean for it (the contract test requires one).
3. If it needs an input, add it to `IntentInputs`, check it in `AnswerService.resolveInputs` and pass it in `Run.execute`.
4. If its passages do not come from a search, add the reading step next to `SummaryReader` / `ResearchTools` and branch in
   `Run.execute`.
5. UI: one entry in `INTENTS` (`features/conversations/intents.ts`) and, for an input, the control in `IntentSelector`.

## Pitfalls

- The intent of an answer is `message.intent` of the answer row, not of its question; code that shows or reuses "the intent"
  of an answer reads the answer.
- A routed intent is decided once; do not route again when an answer is made again.
- A new routing option changes what `route-intent` offers: bump its version and re-check `PromptContractTest`.
