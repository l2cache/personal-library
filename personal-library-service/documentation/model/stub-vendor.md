# Stub vendor

An offline vendor that serves every role. Integration tests, the e2e stack and any run with
`personal-library.model-profile=stub` (`application-stub.yml`) use it.

## Code locations

- `model/internal/StubVendor`, `StubBatchGateway`, `PingStubResponder`; `model/StubResponder` is the extension point.

## Behavior

- Under the `stub` profile the resolver sends every call to `stub` and ignores API keys. The call row still records the
  vendor and model that were requested, so e2e runs exercise the real resolution logic.
- Generation: the `StubResponder` bean whose `promptId()` equals the prompt id builds the text from the rendered
  request. A prompt without a responder fails the call, which keeps tests honest about what they rely on.
  `system/ping` answers with the word it was asked to repeat. `StubResponder.Request.attachments()` lists the images
  that were sent with the request, so a responder can show that it received them.
- Embeddings: deterministic hashed bag-of-words vectors, so texts that share words are closer. The size is that of the
  model that was requested (for example 1536 for `text-embedding-3-small`, 3072 for `-large`); 1024 only when the stub
  itself is requested.
- Batches: items are answered at submit; `personal-library.models.stub.batch-latency` (default `0s`) delays completion.

## How to add a responder

Create a `@Component` implementing `StubResponder` in the module that owns the prompt (`catalog` owns
`IdentifyBookStubResponder`, which answers `catalog/identify-book` with the file name as title and "Stub Author"); component scanning finds it,
there is no registry. Tests can add responders as beans in a `@TestConfiguration`.
