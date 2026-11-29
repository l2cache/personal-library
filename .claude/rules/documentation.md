---
paths:
  - "**/documentation/**/*.md"
---

## Writing `documentation/`

`documentation/` describes the implemented state of the project, for readers who load one topic file at a time.

### Content

- Only project facts.
- Only implemented behavior: `documentation/` never describes, links to, or mentions planned work. When a feature ships,
  copy every needed fact and rationale into the topic file.
- Don't restate what opening one class answers: exact conditions, order values, IDs, method signatures, record field
  lists. Name the class or method that holds the detail instead. Keep what code can't show at a glance: cross-cutting
  maps (e.g., input → output), invariants, ownership, rules, and extension recipes. Reason: duplicated code facts drift.

### Structure

- Small topic files under `documentation/<area>/`, listed in `documentation/index.md` with a "read when" hint. A new
  file gets a row there.
- A topic file has, as needed: a purpose line, code locations, the model or flow, rules (MUST / MUST NOT, each with a
  one-line reason), "How to add …" recipes and pitfalls.
- One file owns each fact; other files link to it instead of repeating it.

### Wording that fails review

Found in 12 of 18 step reviews (Steps 01-15), also in Javadoc and code comments:

- Plan-hinting or time-bound words: "later step", "next step", "future", "will be added/implemented/replaced", "for now",
  "TODO", and delivery step numbers ("Step 12", "Step 12 review"). Domain states are fine ("the text written so far",
  "a submit that is not yet confirmed").
- Usage examples that name something that does not exist (an example prompt id, a class, a file).
- Links to or mentions of `delivery/`.
- Claims the code does not meet (e.g. "validates structured output" when it does not): check each sentence against the
  code.

The `docs-lint` hook (`.claude/hooks/docs-lint.ps1`) flags most of these in the text just written to a
`documentation/*.md` file.

### Checks

- Relative links must resolve.
