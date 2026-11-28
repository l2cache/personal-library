# Classification decisions

Typed classification: a decision asks questions about one piece of text state and gets probability-bearing answers; the
caller branches on `accepted`, which the gateway computes from the thresholds in the decision file. Anything that must
produce new text stays generation ([vendors-and-substitution.md](vendors-and-substitution.md)).

## Code locations

- `model/` (public API) - `ClassificationGateway`, `DecisionCall`, `DecisionPriority`, `DecisionOutcome`,
  `DecisionAnswer`, `StubDecider`.
- `model/internal/` - `DefaultClassificationGateway` (the flow and the call log), `DecisionSpec` /
  `DecisionSpecParser` / `DecisionPromptValidator` (the file, see [decision-files.md](decision-files.md)),
  `DecisionRenderer`, `DecisionSplitter`, `DecisionAcceptance`, `DecisionErrors`, and the vendors:
  `DecisionVendor`, `SpringAiDecisionVendor` with `TypeSafeDecisionVendor`, `OpenAiDecisionVendor`,
  `StubDecisionVendor` / `StubDecisionModel`.
- Wire-contract tests live in `src/test/java/com/personallibrary/model/decision/` with the vendored snapshots in
  `src/test/resources/contracts/`.

## Using the port

```java
DecisionOutcome o = classification.decide(DecisionCall.of("organization/book-tags", variables,
        CallContext.of("classify.book-tags").forBook(bookId)));
o.acceptedItems("applies");              // item keys of the for-each question whose yes was accepted
o.yesNo("applies", "tag-17");            // YesNo(probability, accepted) | Refused
o.choice("kind", entryKey);              // Choice(option, confidence, probabilities, accepted, abstained) | Refused
o.score("overlap");                      // Score(value, nearestLevel, levelLabel, confidence, probabilities, accepted) | Refused
o.model();                               // the versioned id that answered, for example jev-1.14.0
```

- Questions are addressed by their name in the file; a `for-each` question additionally by the item's key. Generated
  vendor names (`applies_0`) never reach callers.
- `accepted` rules: yes-no `probability >= accept-at`; choice `confidence >= accept-at` and the option is not the
  declared `abstain` option (`abstained` is then true); score `confidence >= accept-at` and `nearestLevel >= min-level`
  when declared. Levels count from 0; `nearestLevel` is the most probable level, `value` the probability-weighted
  fractional level.
- `Refused` (a vendor declined one question) is never accepted and is recorded in the call row.
- `DecisionPriority.BACKGROUND` (default) retries patiently, `INTERACTIVE` gives up fast (see Vendors).
- Decisions are always online. There is no batch path and `BatchGateway` accepts generation prompts only; a decision
  inside a batch-mode pipeline stage runs online like any other.

## Flow of one call

1. Load the decision file (hot reload, [prompts.md](prompts.md)); wrong role is `PROMPT_WRONG_ROLE`, wrong variables
   `PROMPT_VARIABLES_MISMATCH`, a template that fails to render `PROMPT_RENDER_FAILED`.
2. Render the state once and every question (expanding `for-each` and `options-from`).
3. Resolve vendor and model with role `classification` (substitution only when a key is absent).
4. Split into vendor requests (below), call them one after another, apply the thresholds, log one row per request.

## Splitting

`DecisionSplitter` estimates tokens as characters / 3 and cuts the questions into requests within the vendor's limits
(`DecisionVendor.Limits`): TypeSafe 64k tokens per request and 32k per question, OpenAI at most 400 questions per request.
The state is repeated in every request; questions are independent, so splitting never changes an answer. A vendor answer
of HTTP 400 that mentions `max_tokens_exceeded` (or a similar too-large wording) halves the failed request and
retries the halves; a single question that is rejected or does not fit fails with `DECISION_TOO_LARGE`. More than 255
options of a choice is `DECISION_TOO_MANY_OPTIONS` at render time, so callers shortlist first.

## Error codes

| Code | Cause |
|---|---|
| `VENDOR_AUTH_FAILED` | 401/403 from the vendor; never substituted, never retried |
| `VENDOR_RATE_LIMITED` | 429 that outlived the retry profile |
| `DECISION_REQUEST_INVALID` | HTTP 400/422 from the vendor (message carries the field path), or the variables cannot form questions (item keys duplicated, a list variable that is not a list); a mapping bug |
| `DECISION_TOO_LARGE`, `DECISION_TOO_MANY_OPTIONS` | see Splitting |
| `MODEL_OUTPUT_INVALID` | an answer of the wrong type, or an option or level the file does not have |

## Call log rows

One `llm_call` row per vendor request, `mode = DECISION`, role `classification`, all sharing the trace; the first row of
a split decision is the `parent_call_id` of the others, and `DecisionOutcome.callId()` is that first row. A failed
request that was then halved keeps its `ERROR` row. Row content on top of [llm-call-log.md](llm-call-log.md):

- `request`: `decisionId`, `state`, and `questions` (key, name, item key, type, rendered instructions, criteria,
  options or levels).
- `parameters`: `thresholds` per question key (`acceptAt` of the answering vendor, `minLevel`, `abstain`),
  `split` as `k/n`, `priority`, `substitution`.
- `result.answers`: per question key the typed answer as the caller sees it, with `accepted` (or `refused`).
- `response`: model, id, usage and the answers as the vendor adapter mapped them. Spring AI's `DecisionResponse` does
  not expose the HTTP body, so this is a reconstruction, not the vendor's JSON.
- Tokens: input and output as the vendor reports them; OpenAI's cached tokens go to `cache_read_tokens`.
- `model_requested` against `model` shows the requested alias against the version that answered.

## Vendors and retries

Vendor adapters are configuration of Spring AI 2.1 models, see [vendors-and-substitution.md](vendors-and-substitution.md).
Two retry profiles per vendor: background (6 retries, backoff 1 s up to 60 s, at most 5 minutes) and interactive (2
retries, at most 10 s). A concurrency limiter per vendor (`personal-library.vendors.<v>.max-concurrency`, default 4)
bounds requests in flight.

## Pitfalls

- The call log row of a decision with an empty `for-each` list has no questions and no vendor request.
- `accept-at-by-vendor` is keyed by the vendor whose calibration answered; the stub uses the requested vendor's, so
  tests exercise the thresholds the real vendor would use.
