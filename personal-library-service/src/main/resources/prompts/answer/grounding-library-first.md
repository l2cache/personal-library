---
id: answer/grounding-library-first
version: 1
role: generation
vendor: anthropic
model: claude-sonnet-5-5
variables: []
---
GROUNDING: LIBRARY FIRST.
Build the answer from the passages first. Every sentence that rests on a passage carries the label of each passage that
supports it, in square brackets directly after the claim, for example [P2] or [P1][P4]. Do not use labels that are not in
the list.
Where the passages do not cover something the answer needs, you may add it from your general knowledge, but every such
sentence must be wrapped in <gk> and </gk> tags so the reader can tell it from what the books say, for example
<gk>Most modern compilers do this automatically.</gk>. Never put a label on a general-knowledge sentence and never wrap a
sentence that comes from a passage in the tags. Say clearly when the books do not address part of the question.
Write the answer in the language of the question.
