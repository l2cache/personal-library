# Model calls and settings

The screens that show what the model layer did and how it is configured.

## Code locations

- `src/features/system/` - `LlmCallList`, `LlmCallDetailPage`, `DecisionAnswers`, `useLlmCalls`, `routes.tsx`.
- `src/features/settings/` - `SettingsPage`, `ModelsPanel`, `PromptRegistry`, `LanguagePanel`, `useModels`, `useUserSettings`, `routes.tsx`.
- Specs: `e2e/model-layer.spec.ts`; component tests next to the components.

## Screens

- `/system/llm-calls` - table of calls, newest first, 25 per page. Every filter of the service is an input (purpose,
  prompt, role, vendor, model, trace, book, conversation, status, from, to); typing is debounced (300 ms) and the
  filters and the page position live in the URL (`?trace=<id>` is how the detail page links to the calls of a
  trace). Paging is keyset: Older follows the `nextCursor` of the service (kept in the URL as `cursor`), Newest clears
  it; there is no total count. A call
  answered by another vendor than requested shows a "substituted" badge with the requested vendor and model.
- `/system/llm-calls/:id` - one call: status and error, model (requested vs effective), prompt id and version with an
  on-demand view of the exact prompt revision with a line diff against the revision in use now, tokens, latency, trace link, parent call, parameters, request, answer
  and response JSON. Sections that are null are not rendered. JSON and text above 1500 characters start collapsed and, once expanded, are drawn through a windowed viewer (`shared/LargeText.tsx`), so a response of several megabytes costs a few DOM nodes. A status `cancelled` marks a stream whose consumer went away.
- A call with mode `DECISION` shows a "Decision" section above the parameters (`DecisionAnswers`): one row per
  question with its type and instructions, the answer (yes probability; chosen option with all option probabilities;
  level, fractional score and level probabilities; or the refusal), the threshold the gateway applied (accept-at, min
  level, abstain option, reject-at) and an accepted / not accepted badge; a refused answer, a failed one (with its code),
  a "confident no" and a choice decided locally by the gateway are written out in the answer column, plus the requested model next to the one that answered
  and, for a split decision, which request of the decision this row is. The section reads `result.answers`,
  `request.questions` and `parameters.thresholds` of the call.
- `/settings` - "Models": vendors with key present / absent and availability per role, a "Test model" button per
  generation vendor (runs the ping prompt, shows the answer, tokens, latency and a link to the logged call) and a "Test
  decisions" button per classification vendor (runs `system/ping-decision`, the answer lists the three questions, a refused or failed one as such),
  a "Classification decisions" line with the vendor and pinned model the decision files request, who answers and
  whether that is a substitution or a role switch (or why nobody can), the substitutions with whether they are in effect, and the catalog. "Prompts": every prompt file with version, source and
  validity; an invalid edit shows its error and that the previous version stays in use, a version that went backwards shows its warning, and "Revisions" lists the stored revisions by last activation with the one in use marked.

Both are reached from the footer links "Model calls" and "Settings". A failed test call is a normal 200 response with
`ok=false`, an error code and a message, shown in the same panel.

## Data

`api.llmCalls`, `api.llmCall`, `api.modelsOverview`, `api.testModel`, `api.prompts`, `api.promptRevision` in
`api/client.ts`. After a test call the `llm-calls` queries are invalidated.
