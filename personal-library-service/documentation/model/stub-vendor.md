# Stub vendor

An offline vendor that serves every role (generation, classification, embeddings). Integration tests, the e2e stack and any run with
`personal-library.model-profile=stub` (`application-stub.yml`) use it.

## Code locations

- `model/internal/StubVendor`, `StubBatchVendor`, `PingStubResponder`; `model/StubBatchControl`; `model/StubResponder` is the extension point.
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
- Reranking: the scores are the order given (the first document highest); a `StubReranker` bean (at most one; `model/StubReranker`) scripts them and may return null to keep the order. Tokens are estimated from the lengths.
- Decisions: `StubDecisionModel` is a real Spring AI `DecisionModel`, so the gateway's mapping, thresholds, splitting and
  logging run unchanged. Without a script it answers lexically: the share of an option's (a level's, a criterion's)
  words that occur in the state, turned into probabilities by a fixed softmax; the answering model is `stub`. A
  `StubDecider` bean whose `decisionId()` equals the decision id scripts verdicts per question key (`StubDecider.yes`,
  `choose`, `score`, `refuse`); questions it leaves out stay lexical. Thresholds are those of the vendor that was
  requested.
- Batches (`StubBatchVendor`, the stub's batch API behind [batch.md](batch.md)): requests are answered at submit, but the batch
  reports "in progress" until `personal-library.models.stub.batch-latency` (default `0s`) has passed and it was polled
  `batch-polls` (default 0) times; `batch-max-requests` (default 10,000) is its request limit, so a test can force a split.
  Batches live in memory. `StubBatchControl` (a bean) makes the next batches misbehave like a real vendor: `failNextRequests`,
  `expireNextRequests`, `expireNextBatches`, `loseNextSubmits` (the vendor takes the batch, our side gets an error),
  `refuseNextSubmits`, `hold`/`release` (nothing ends), `pollsBeforeEnd`, `reverseResults`; `reset()` in an `@AfterEach`. The e2e
  stack sets a latency of 12 s so that the pending state can be looked at.

`processing` owns the stubs of its files (`TocStubs`): `processing/toc-parse` answers with a regular expression over the
contents text, `processing/toc-page` says a page is contents when it lists entries whose page numbers rise, and
`processing/section-kind` applies the keyword and level rule at confidence 0.8 to 0.9. A test can switch
`TocStubs.Controls`: a limit on the length of the `processing/toc-parse` answer (a longer one is cut off and reported
with the finish reason `length`, as at a vendor's output limit), an answer of that prompt that is not the schema's JSON
(finish reason `stop`), a vendor failure of that prompt, and failures of the two decisions.

`knowledge` owns the stubs of its files (`KnowledgeStubs`): `knowledge/extract-knowledge` takes the three most frequent
words of seven letters or more of a part as its concepts and reads `see "Title" by Author Name.` as a reference;
`knowledge/merge-concepts` makes every concept new unless a test names the concept it is the same as; `knowledge/resolve-reference`
chooses the candidate whose title matches the reference; `knowledge/section-overlap` scores the passages by their shared words
and names a shared concept as the topic. A test can switch `KnowledgeStubs.Controls`: a vendor failure or an invalid answer
of the extraction, a vendor that rejects its requests, decisions that are all refused, answers below the threshold, a level for the overlap and no topic.

## How to add a decider

Create a `@Component` implementing `StubDecider` next to the code that owns the decision file; component scanning finds
it. Keys of the returned map are `name` or, for a `for-each` question, `name#itemKey`.

## How to add a responder

Create a `@Component` implementing `StubResponder` in the module that owns the prompt (`catalog` owns
`IdentifyBookStubResponder`, which answers `catalog/identify-book` with the file name as title and "Stub Author"); component scanning finds it,
there is no registry. Tests can add responders as beans in a `@TestConfiguration`.
