# Stub vendor

An offline vendor that serves every role (generation, classification, embeddings). Integration tests, the e2e stack and any run with
`personal-library.model-profile=stub` (`application-stub.yml`) use it.

## Code locations

- `model/internal/StubVendor`, `StubBatchGateway`, `PingStubResponder`; `model/StubResponder` is the extension point.
- `model/internal/StubDecisionVendor`, `StubDecisionModel`; `model/StubDecider` is the extension point for decisions.

## Behavior

- Under the `stub` profile the resolver sends every call to `stub` and ignores API keys. The call row still records the
  vendor and model that were requested, so e2e runs exercise the real resolution logic.
- Generation: the `StubResponder` bean whose `promptId()` equals the prompt id builds the text from the rendered
  request. A prompt without a responder fails the call, which keeps tests honest about what they rely on.
  `system/ping` answers with the word it was asked to repeat. `StubResponder.Request.attachments()` lists the images
  that were sent with the request, so a responder can show that it received them. `StubResponder.finishReason(request,
  answer)` says why the stub stopped (default `stop`; `length` simulates an answer cut off at the output limit); it
  becomes the finish reason of the call row and of `GenerationResult.finishReason()`.
- Embeddings: deterministic hashed bag-of-words vectors, so texts that share words are closer. The size is that of the
  model that was requested (for example 1536 for `text-embedding-3-small`, 3072 for `-large`); 1024 only when the stub
  itself is requested.
- Decisions: `StubDecisionModel` is a real Spring AI `DecisionModel`, so the gateway's mapping, thresholds, splitting and
  logging run unchanged. Without a script it answers lexically: the share of an option's (a level's, a criterion's)
  words that occur in the state, turned into probabilities by a fixed softmax; the answering model is `stub`. A
  `StubDecider` bean whose `decisionId()` equals the decision id scripts verdicts per question key (`StubDecider.yes`,
  `choose`, `score`, `refuse`); questions it leaves out stay lexical. Thresholds are those of the vendor that was
  requested.
- Batches: items are answered at submit; `personal-library.models.stub.batch-latency` (default `0s`) delays completion.

`processing` owns the stubs of its files (`TocStubs`): `processing/toc-parse` answers with a regular expression over the
contents text, `processing/toc-page` says a page is contents when it lists entries whose page numbers rise, and
`processing/section-kind` applies the keyword and level rule at confidence 0.8 to 0.9. A test can switch
`TocStubs.Controls`: a limit on the length of the `processing/toc-parse` answer (a longer one is cut off and reported
with the finish reason `length`, as at a vendor's output limit), an answer of that prompt that is not the schema's JSON
(finish reason `stop`), a vendor failure of that prompt, and failures of the two decisions.

## How to add a decider

Create a `@Component` implementing `StubDecider` next to the code that owns the decision file; component scanning finds
it. Keys of the returned map are `name` or, for a `for-each` question, `name#itemKey`.

## How to add a responder

Create a `@Component` implementing `StubResponder` in the module that owns the prompt (`catalog` owns
`IdentifyBookStubResponder`, which answers `catalog/identify-book` with the file name as title and "Stub Author"); component scanning finds it,
there is no registry. Tests can add responders as beans in a `@TestConfiguration`.
