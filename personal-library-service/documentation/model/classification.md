# Classification decisions

Typed classification: a decision asks questions about one piece of text state and gets probability-bearing answers; the
caller branches on `accepted`, which the gateway computes from the thresholds in the decision file. Anything that must
produce new text stays generation ([vendors-and-substitution.md](vendors-and-substitution.md)).

## Code locations

- `model/` (public API) - `ClassificationGateway`, `DecisionCall`, `DecisionPriority`, `DecisionOutcome`,
  `DecisionAnswer`, `StubDecider`, `DecisionProperties`.
- `model/internal/` - `DefaultClassificationGateway` (the flow and the call log), `DecisionSpec` /
  `DecisionSpecParser` / `DecisionPromptValidator` (the file, see [decision-files.md](decision-files.md)),
  `DecisionRenderer`, `DecisionSplitter`, `DecisionAcceptance`, `DecisionErrors`, and the vendors:
  `DecisionVendor`, `SpringAiDecisionVendor` with `TypeSafeDecisionVendor`, `OpenAiDecisionVendor`,
  `StubDecisionVendor` / `StubDecisionModel`; `RawExchange` and `LenientDecisionParser` for the vendor's raw response.
- Wire-contract tests live in `src/test/java/com/personallibrary/model/decision/` with the vendored snapshots in
  `src/test/resources/contracts/`.

## Using the port

```java
DecisionOutcome o = classification.decide(DecisionCall.of("area/some-decision", variables,
        CallContext.of("purpose.name")));
o.acceptedItems("applies");              // item keys of the for-each question whose yes was accepted
o.yesNo("applies", "tag-17");            // YesNo(probability, accepted, confidentNo) | Refused | Failed
o.choice("kind", entryKey);              // Choice(option, confidence, probabilities, accepted, abstained, local) | ...
o.score("overlap");                      // Score(value, nearestLevel, levelLabel, confidence, probabilities, accepted) | ...
o.model();                               // the versioned id that answered, for example jev-1.14.0
```

- Questions are addressed by their name in the file; a `for-each` question additionally by the item's key. Generated
  vendor names (`applies_0`) never reach callers.
- An unknown question name or item key throws `DECISION_QUESTION_UNKNOWN` in every accessor (`accepted`, `acceptedItems`,
  `itemKeys`, `answer`, `usable`, and the typed ones), so a typo is never read as "nothing accepted". An existing
  `for-each` question over an empty list is known and has no items.
- `accepted` rules: yes-no `probability >= accept-at`; choice `confidence >= accept-at` and the option is not the
  declared `abstain` option (`abstained` is then true); score `confidence >= accept-at` and `nearestLevel >= min-level`
  when declared. Levels count from 0; `nearestLevel` is the most probable level, `value` the probability-weighted
  fractional level.
- **Yes, no or unsure.** A yes-no answer is accepted at or above `accept-at`, a confident no at or below `reject-at`
  (`YesNo.confidentNo()`, `DecisionOutcome.confidentNoItems`), unsure in between (`YesNo.isUnsure()`). `reject-at`
  defaults to half of the effective `accept-at` and can be overridden per vendor.
- **No usable answer is explicit.** `DecisionAnswer.isUsable()`, `isRefused()`, `isFailed()`, `isLocal()` and `problem()`
  need no pattern matching; `DecisionOutcome.unusableAnswers()` and `complete()` summarise a decision.
  - `Refused`: the vendor declined the question.
  - `Failed(code, reason)`: the vendor's answer to this question was invalid (`MODEL_OUTPUT_INVALID`: wrong type, an
    option or level the file does not have, a missing answer, a probability outside 0..1) or the question could not be
    asked (`DECISION_NO_OPTIONS`). Neither is ever accepted.
- **Confidence is not comparable across vendors.** The same number from two vendors, or from two model versions of one
  vendor, means different things. `accept-at-by-vendor` (and `reject-at-by-vendor`) is the calibration mechanism: set the
  threshold per vendor from observed answers, and prefer a pinned model version so the calibration stays valid.
- `DecisionPriority.BACKGROUND` (default) retries patiently, `INTERACTIVE` gives up fast (see Vendors).
- Decisions are always online. There is no batch path and `BatchGateway` accepts generation prompts and embeddings only ([batch.md](batch.md)); a decision
  inside a batch-mode pipeline stage runs online like any other.

## All or nothing, precisely

| Situation | Result |
|---|---|
| Wrong role, variables not matching the declaration, a template or variable path that does not render, duplicate item keys, a blank or duplicate option name, more options than the vendors take (`DECISION_TOO_MANY_OPTIONS`), no usable vendor | The whole decision fails before any vendor request; one `ERROR` row |
| A vendor request fails (auth, rate limit, timeout, invalid request, too large that cannot be split further, after retries) | The whole decision fails with that error. Requests already answered stay logged (`SUCCEEDED` rows); their answers are not returned |
| A choice question that ends with fewer than two options (for example `options-from` over an empty list plus an escape option) | Decided locally, see below; the other questions are sent |
| One question's answer is invalid, or a question is refused | The decision succeeds; that question is `Failed` / `Refused`, the valid answers are returned |

Local decision: with exactly one option the gateway answers with that option, `confidence` 1, `local()` true and
`accepted` false (the model did not say it; `abstained` is true when that option is the `abstain` one, which is the
normal "no existing tag matches" case). With no option the answer is `Failed(DECISION_NO_OPTIONS)`. Locally decided
questions are not sent, are listed under `decidedLocally` in the request of the first row, and appear in its result with
`"local": true`. A decision whose questions are all local, or empty, sends nothing and still leaves one row.

## Flow of one call

1. Load the decision file (hot reload, [prompts.md](prompts.md)); wrong role is `PROMPT_WRONG_ROLE`, wrong variables
   `PROMPT_VARIABLES_MISMATCH`, a template that fails to render `PROMPT_RENDER_FAILED`.
2. Render the state once and every question (expanding `for-each` and `options-from`; option names are normalised to
   Unicode NFC without surrounding whitespace and duplicates after that are an error).
3. Resolve vendor and model with role `classification` (substitution only when a key is absent).
4. Answer the local questions, split the rest into vendor requests (below), call them one after another, apply the
   thresholds, log one row per request.

## Splitting

`DecisionSplitter` estimates tokens as characters / 3 plus a fixed overhead for the structure around every question and
option (`DecisionSplitter.tokens`; the vendor counts that structure, and without it a 213-question request that the
estimate put under the limit was rejected as too large) and cuts the questions into requests within the application's
budget for the vendor (`personal-library.decision.<vendor>.max-request-tokens`, `.max-question-tokens`,
`.max-questions`; defaults in `application.yml`). These are our budgets, chosen inside what the vendor documents, not
numbers the vendor reports; the only hard vendor limit modelled is the number of questions per OpenAI request. The
state is repeated in every request; questions are independent, so splitting never changes an answer. A vendor answer of
HTTP 400 that says the request is too large halves the failed request and retries the halves; a single question that
is rejected or does not fit fails with `DECISION_TOO_LARGE`.

## Error codes

| Code | Cause |
|---|---|
| `VENDOR_AUTH_FAILED` | 401/403 from the vendor; never substituted, never retried |
| `VENDOR_RATE_LIMITED` | 429 that outlived the retry profile, or no request slot became free within the profile's deadline |
| `MODEL_CALL_TIMEOUT` | The attempts and backoff of one request did not finish within the profile's deadline |
| `DECISION_REQUEST_INVALID` | HTTP 400/422 from the vendor (message carries the field path), or the variables cannot form questions; a mapping bug |
| `DECISION_TOO_LARGE`, `DECISION_TOO_MANY_OPTIONS` | see Splitting |
| `DECISION_QUESTION_UNKNOWN`, `DECISION_QUESTION_TYPE` | A caller asked the outcome for a question that does not exist, or with the wrong type |

## Call log rows

One `llm_call` row per vendor request, `mode = DECISION`, role `classification`, all sharing the trace; the first row of
a split decision is the `parent_call_id` of the others, and `DecisionOutcome.callId()` is that first row. A failed
request that was then halved keeps its `ERROR` row. Row content on top of [llm-call-log.md](llm-call-log.md):

- `request`: `decisionId`, `state`, `questions` (key, name, item key, type, rendered instructions, criteria, options or
  levels) and `decidedLocally`.
- `parameters`: `thresholds` per question key (`acceptAt` of the answering vendor, `rejectAt` for yes-no, `minLevel`,
  `abstain`), `split` as `k/n`, `priority`, `substitution`.
- `result.answers`: per question key the typed answer as the caller sees it, with `accepted`, `confidentNo`, `local`
  or `refused` / `failed` (with `code` and `reason`).
- `response`: **the vendor's response as received**, for successful and failed requests alike: `status` and `body` (JSON
  when it is JSON) of the final attempt, `attemptCount`, and the earlier attempts under `retried` (each with `status` and
  `body`, or `error` when no response arrived). Headers are never stored. The typed, mapped view is in `result`. A row
  without any HTTP exchange (the stub, a request that never left) has no raw body; for the stub it holds what the stub
  produced.
- Tokens: input and output as the vendor reports them; OpenAI's cached tokens go to `cache_read_tokens`.
- `model_requested` against `model` shows the requested alias against the version that answered.

How the raw body is captured: an HTTP interceptor on each vendor's client (a Spring `RestClient` interceptor for
TypeSafe, an OkHttp interceptor for OpenAI) buffers every response of the request running on the current thread; the
exchange is bound to that thread with a `ScopedValue`, so concurrent requests cannot see each other's bytes.

One more behaviour of the Spring AI response objects: they reject a response as a whole when a single answer is invalid.
The adapter then re-reads the captured body question by question (`LenientDecisionParser`), which is how valid answers
survive an invalid one.

## Vendors, retries and deadlines

Vendor adapters are configuration of Spring AI 2.1 models, see [vendors-and-substitution.md](vendors-and-substitution.md).
`personal-library.decision` (`DecisionProperties`, defaults in `application.yml`) sets two profiles, `background` and
`interactive`, each with `max-retries`, `attempt-timeout`, `total-deadline` and the backoff.

- `attempt-timeout` is the per-attempt timeout of the vendor client; the retry count and backoff are the client's.
- `total-deadline` is enforced by the adapter itself: waiting for a request slot longer than it ends as
  `VENDOR_RATE_LIMITED`; once the request has a slot, all attempts and backoff must finish within it or the request is
  cancelled and ends as `MODEL_CALL_TIMEOUT`.
- Slots: background requests share `personal-library.vendors.<vendor>.max-concurrency`; interactive requests have their
  own `personal-library.decision.interactive-slots`, so they never queue behind background retries.

## Pitfalls

- A decision with an empty `for-each` list has no vendor request and one row.
- `accept-at-by-vendor` is keyed by the vendor whose calibration answered; the stub uses the requested vendor's, so
  tests exercise the thresholds the real vendor would use.
