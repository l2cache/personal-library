# Configuration

Which settings the stack passes to the service, where API keys come from and how the prompts directory is mounted.

## Code locations

- `compose.yaml` - `service.environment` and `service.volumes`.
- `.env.example` - every variable with its default.
- `scripts/common.ps1` - `Import-UserScopeVariables`.

## API keys

| Variable | Used for |
|---|---|
| `PL_ANTHROPIC_API_KEY` | Anthropic generation |
| `PL_OPENAI_API_KEY` | OpenAI generation, classification decisions (`gpt-6-luna`) and embeddings |
| `PL_VOYAGE_API_KEY` | Passed through, empty by default |
| `PL_TYPESAFE_API_KEY` | TypeSafe classification decisions (Jev); without it the decisions go to OpenAI (`gpt-6-luna`) |

The owner keeps the keys at Windows user scope. A shell started before they were added does not have them;
`up.ps1` and `recreate.ps1` copy any missing one from user scope into the process. The names are the same inside the
container. A key MUST NOT be printed, logged or committed. A missing key makes the vendor unavailable (the service
substitutes or fails per call, see the service documentation on vendors); it never stops the service from starting.

## Model profile

`PL_MODEL_PROFILE` (default `default`) becomes `SPRING_PROFILES_ACTIVE`. `stub` runs every model call offline through the
stub vendor and ignores the keys; the e2e stack always uses it. The Settings page shows the profile and which vendors
are available per role.

## Embedding space and role switches

`personal-library.models.embeddings` (default `voyage` / `voyage-4`, so `PL_VOYAGE_API_KEY` decides between Voyage and the
OpenAI substitute) names the space of a new installation only. Once a space is active the owner's switch in Settings
("Embedding spaces") decides, it is stored in the database and survives `recreate.ps1`; changing the configuration does
not switch an installation that already has an active space whose vendor key is present. A deploy, a restart or an
upload never starts a switch. There is one exception that needs no owner action: while the key of the active space
(`PL_VOYAGE_API_KEY` for `voyage/voyage-4`) is missing, the configured model after substitution (`openai/text-embedding-3-small`)
becomes the active space and every book is embedded there at the next job run with the OpenAI key (this spends on that
vendor). The service logs a WARN "EMBEDDING SPACE FALLBACK", and Settings, "Embedding spaces" shows that the space fell back and
from which one; once the key is back the owner switches back there (the old space still holds its vectors, so only what was
added meanwhile is embedded). The space does not return by itself. `personal-library.models.roles.<role>` is the configured default of a role switch;
the owner's switch in Settings overrides it. The e2e stack has a second stub space (`stub/stub-wide`, 1,536 dimensions), a 3,072-dimension one (`stub/stub-huge`, halfvec index) and one beyond any index (`stub/stub-colossal`, 5,000, refused).

## Passage reranker

`personal-library.retrieval.rerank.*` (service `application.yml`): `enabled` (unset: on while the Voyage key is present or the profile is `stub`; `false` turns the reranker off), `vendor`/`model` (`voyage`/`rerank-2.5`), `candidates` (60), `max-document-chars` (4000), `timeout` (4s), `pause` (30s: after a timeout, server error or I/O failure the reranker is skipped for this long). The operator's switch is the environment variable `PERSONAL_LIBRARY_RETRIEVAL_RERANK_ENABLED` (`false` turns it off, `true` turns it on and reports a missing key with every search, empty or unset follows the default), which `compose.yaml` passes to the service; it takes effect when the container is recreated. The cost is per search, and an answer can make several (a comparison one per author, research one per tool call). It uses `PL_VOYAGE_API_KEY`; without the key
searches run in the similarity order of the candidate pool without a reranker call. Details: service `retrieval/passage-retrieval.md`.

## Prompts mount

`personal-library-service/src/main/resources/prompts` on the host is mounted read-only at `/app/prompts` and
`PL_PROMPTS_DIR=/app/prompts` points the service at it. The service reads prompt files on every use, so editing a file
on the host changes the next model call with no rebuild and no restart. The same files are also inside the image as the
fallback. The e2e overlay inherits the mount.
