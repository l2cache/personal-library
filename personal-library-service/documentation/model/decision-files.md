# Decision files

A decision file is a prompt file with `role: classification`: frontmatter that declares the questions, a body that holds
the state template and each question's instructions. The same file drives every classification vendor; nothing vendor
specific appears in it except the requested vendor and model and optional per-vendor thresholds. Hot reload, revisions
and the "invalid edit keeps the last valid revision" rule are those of [prompts.md](prompts.md).

## Code locations

- `src/main/resources/prompts/<area>/<name>.md` (shipped: `system/ping-decision`).
- `model/internal/DecisionSpecParser` (structure and limits), `DecisionPromptValidator` (the `PromptValidator` bean of
  the role: templates, variables, vendor), `DecisionRenderer` (rendering and expansion).

## Format

```markdown
---
version: 1
role: classification
vendor: typesafe            # requested vendor
model: jev-1.14.0           # requested model; pin a version, thresholds are tuned per model version
variables: [message]
questions:
  billing:
    type: yes-no
    criteria: { yes: ..., no: ... }
    accept-at: 0.7
    accept-at-by-vendor: { openai: 0.75 }
  tone:
    type: choice
    options: { angry: An upset message, calm: A neutral message }
  urgency:
    type: score
    levels: [ { label: can-wait, description: ... }, { label: today, description: ... } ]
    min-level: 1
---
## State
{{message}}

## Question billing
Is this message about billing?
```

Question keys: `type` (`yes-no`, `choice`, `score`), `for-each`, `criteria` (yes-no: `yes`/`no` text), `options`
(choice: name to description), `options-from` with `option-name` / `option-description`, `levels` (score, ordered, each
`label` and `description`), `abstain`, `accept-at` (0..1, default 0.5), `accept-at-by-vendor`, `min-level`. Unknown keys
are an error. The body needs `## State` and one `## Question <name>` section per question; every template is Mustache.

- `for-each: <variable>` expands the question once per list item. In the question's templates `{{item.*}}` is the item
  and `{{index}}` its position. A map item's `key` entry (otherwise the item itself for a string or number, otherwise
  the position) is the **item key** callers use; keys must be unique.
- `options-from: item.candidates` builds choice options from a list (a path through the variables); each entry is
  rendered with `option-name` and `option-description`, whose templates see the entry's fields (`{{key}}`, `{{name}}`)
  as well as the variables. Static `options` are appended, so an escape option such as `NEW` comes last. `abstain` names
  one of the static options.
- The state is rendered once and cannot use `{{item}}`.

## Limits (the portable ones, checked at load)

Choice 2 to 255 options (dynamic options are checked per call), score 2 to 10 levels, thresholds 0 to 1, `min-level` a
valid level index, `abstain` a static option, question names letters, digits and `-` and not ending in a number
suffix. The vendor must serve the classification role (`typesafe`, `openai`, `stub`). Declared and used variables must
agree (`item` and `index` are implicit).

## Pitfalls

- YAML 1.1 reads the bare keys `yes`, `no`, `on`, `off` as booleans. `criteria` accepts `yes`/`no` as written, but an
  option name such as `yes` or `no` must be quoted (`"yes": ...`).
- A threshold edit is a new revision (the hash changes) even without a version bump; bump `version` anyway.
- `jev-latest` can be requested for experiments; the call row records the version that answered next to it.

## How to add a decision

1. Create `src/main/resources/prompts/<area>/<name>.md` with the structure above and `version: 1`.
2. Call it with `ClassificationGateway.decide(DecisionCall.of(id, variables, context))` and branch on `accepted`
   ([classification.md](classification.md)).
3. Optionally add a `StubDecider` bean for scripted answers in offline tests ([stub-vendor.md](stub-vendor.md)); the
   generic stub answers every file without one, which is what `PromptContractTest` relies on to render and run each
   shipped decision file.
