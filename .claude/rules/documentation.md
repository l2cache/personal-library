---
paths:
  - "documentation/**/*.md"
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

### Checks

- Relative links must resolve.
