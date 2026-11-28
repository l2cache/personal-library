# Prompts

Prompts are Markdown files with YAML frontmatter, read from disk on every use.

## Code locations

- `src/main/resources/prompts/<area>/<name>.md` - the files; the id is the path without extension (`system/ping`).
- `model/PromptRepository`, `PromptDocument`, `PromptStatus`, `PromptRevision`, `PromptValidator`.
- `model/internal/` - `DefaultPromptRepository`, `PromptSources`, `PromptFileParser`, `PromptTemplates`,
  `GenerationPromptValidator`.
- `model/web/PromptsController` - `GET /api/prompts`, `GET /api/prompts/revisions?promptId=`,
  `GET /api/prompt-revisions/{id}`. Prompt ids contain slashes, so the revisions endpoint takes the id as a query
  parameter.

## File format

Frontmatter keys: `id`, `version` (integer; bump it on every meaningful edit), `role`, `vendor`, `model`, `effort`,
`max-tokens`, `variables` (the declared variable names). The body has a `## System` and a `## User` section rendered
with Mustache (JMustache). A call that supplies other variables than the declared ones, or omits one, fails with
`PROMPT_VARIABLES_MISMATCH`.

## Hot reload

- `PromptSources` looks in the directory `personal-library.prompts.directory` (`PL_PROMPTS_DIR`) first, then in the
  classpath copy. In compose the host directory `personal-library-service/src/main/resources/prompts` is mounted
  read-only at `/app/prompts`, so an edit on the host is live without a rebuild or restart.
- The file is read and hashed (SHA-256) on every use; there is no mtime check and no watcher. Reason: nothing can go
  stale and the cost is a small file read.
- Each distinct content is stored once in `prompt_revision` (unique on prompt id and hash). The call row references the
  revision, so the exact text behind a past call is always recoverable.
- An edit that does not validate (bad YAML, undeclared variable, wrong role) is reported by `/api/prompts` with its
  error while the **last valid revision stays in use**. Reason: a typo must not take down a feature.

## Validators

`PromptValidator` beans check a draft per role (`GenerationPromptValidator` for `generation`). A new role's prompts need
their own validator bean.

## How to add a prompt

1. Create the file under `src/main/resources/prompts/<area>/`, set `id` equal to the path and `version: 1`.
2. Declare every variable used in the template.
3. Call it through `GenerationGateway` with a `PromptCall`; add a `StubResponder` for the id if offline tests need an
   answer ([stub-vendor.md](stub-vendor.md)).
4. Every later edit bumps `version`.

Shipped prompts: `system/ping` (the Settings "Test model" button) and `catalog/identify-book` (book identification at
upload, with the structured-output schema `schemas/identify-book.json` named by `output-schema`; see
[../catalog/catalog-ready-processing.md](../catalog/catalog-ready-processing.md)).
