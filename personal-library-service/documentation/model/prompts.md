# Prompts

Prompts are Markdown files with YAML frontmatter, read from disk on every use.

The frontmatter is read as **YAML 1.2** (snakeyaml-engine, JSON-style scalars) for every role: only `true`, `false`,
`null`, integers and decimals are non-text, so `yes`, `no`, `on`, `off`, `007`, `1_0`, `1:30`, `~` and dates stay the
text that was written. Duplicate keys in a mapping are an error, and every mapping key must be text (a key that reads as
`true`, `null` or a number is refused with "put it in quotes").

## Code locations

- `src/main/resources/prompts/<area>/<name>.md` - the files; the id is the path without extension (`system/ping`).
- `model/PromptRepository`, `PromptDocument`, `PromptStatus`, `PromptRevision`, `PromptValidator`.
- `model/internal/` - `DefaultPromptRepository`, `PromptSources`, `PromptFileParser`, `PromptTemplates`,
  `GenerationPromptValidator`.
- `system/web/PromptsController` - `GET /api/prompts`, `GET /api/prompts/revisions?promptId=`,
  `GET /api/prompt-revisions/{id}`. Prompt ids contain slashes and a path variable cannot span them in front of a
  following segment (`{id}/revisions`), and an encoded `%2F` is rejected by Tomcat and decoded by proxies, so the
  revisions endpoint takes the id as a query parameter.

## File format

Frontmatter keys: `id`, `version` (integer; bump it on every meaningful edit), `role`, `vendor`, `model`, `effort`,
`max-tokens`, `output-schema` (a JSON schema file below the prompts root; a property marked `"x-enum-from": "<name>"` becomes an `enum` of the values the caller gives under that name in `PromptCall.schemaEnums`, resolved in `OutputSchemas` before the schema is logged, validated against and sent; without values it is a plain property), `variables` (the declared variable names).
The frontmatter is closed by the first line that is exactly `---`. The body has a `## System` and a `## User` section
rendered with Mustache (JMustache). A call that supplies other variables than the declared ones, or omits one, fails
with `PROMPT_VARIABLES_MISMATCH`.

## Which files are prompts

A prompt is a `.md` file in a sub-directory of the prompts root. Ignored: files directly in the root (for example a
`README.md`), files whose name starts with `.` or `_`, and any `README.md`. A prompt file whose path cannot be a prompt
id (spaces and the like) is listed by `/api/prompts` as invalid with the reason, never dropped silently.

## Hot reload

- `PromptSources` looks in the directory `personal-library.prompts.directory` (`PL_PROMPTS_DIR`) first, then in the
  classpath copy. In compose the host directory `personal-library-service/src/main/resources/prompts` is mounted
  read-only at `/app/prompts`, so an edit on the host is live without a rebuild or restart.
- The file is read and hashed (SHA-256) on every use; there is no watcher. Reason: nothing can go stale and the cost is a
  small file read. A file modified less than 300 ms ago is read again until two reads agree, so a half-written file
  (an editor saving) is not judged; a file that fails validation is never recorded as a revision.
- Each distinct content is stored once in `prompt_revision` (unique on prompt id and hash). The call row references the
  revision, so the exact text behind a past call is always recoverable.
- Revisions are recorded in a transaction of their own (`REQUIRES_NEW`) and only then published in the in-memory slot.
  Reason: the call log is written independently of the caller's transaction and has a foreign key to the revision, and
  a caller that rolls back must neither lose the call's log row nor leave the slot pointing at a row that is gone.
  `prompt_revision` rows are append-only.
- `last_activated_at` of a revision is set whenever that content becomes the active one, also when the file returns to
  older content. Revisions are listed by it, newest first, and `/api/prompts/revisions` flags the one in use
  (`active`).

## Validation

Core keys are checked by the repository; `PromptValidator` beans check the rest per role (`GenerationPromptValidator`
for `generation`, `DecisionPromptValidator` for `classification`, see [decision-files.md](decision-files.md)). The
generation validator checks: effort, token limit, output schema file, the section structure, that **both sections compile as
Mustache** (an unclosed `{{#section}}` is invalid), and that declared and used variables agree.

- An edit that does not validate is reported by `/api/prompts` with its error while the **last valid revision stays in
  use**. Reason: a typo must not take down a feature.
- A file in the prompts directory that was never valid falls back to the packaged copy of the same id (if there is
  one) and still reports its own error, so the broken file is visible instead of silently ignored.
- A version lower than one used before is accepted (reverting is legitimate) but `/api/prompts` carries a `warning`.

## How to add a prompt

1. Create the file under `src/main/resources/prompts/<area>/`, set `id` equal to the path and `version: 1`.
2. Declare every variable used in the template.
3. Call it through `GenerationGateway` with a `PromptCall`; add a `StubResponder` for the id if offline tests need an
   answer ([stub-vendor.md](stub-vendor.md)).
4. Every later edit bumps `version`.

Shipped prompts: `system/ping` (the Settings "Test model" button), the decision file `system/ping-decision` (the
"Test decisions" button) and `catalog/identify-book` (book identification at upload, with the structured-output schema
`schemas/identify-book.json` named by `output-schema`; see
[../catalog/catalog-ready-processing.md](../catalog/catalog-ready-processing.md)). The contents prompt
`processing/toc-parse` (schema `schemas/toc-parse.json`) and the decisions `processing/toc-page` and
`processing/section-kind` belong to [../processing/toc-and-sections.md](../processing/toc-and-sections.md). Each gateway
accepts only its own
role (`PROMPT_WRONG_ROLE`).
