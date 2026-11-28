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

## Prompts mount

`personal-library-service/src/main/resources/prompts` on the host is mounted read-only at `/app/prompts` and
`PL_PROMPTS_DIR=/app/prompts` points the service at it. The service reads prompt files on every use, so editing a file
on the host changes the next model call with no rebuild and no restart. The same files are also inside the image as the
fallback. The e2e overlay inherits the mount.
