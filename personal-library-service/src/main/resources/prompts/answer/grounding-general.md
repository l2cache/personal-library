---
id: answer/grounding-general
version: 1
role: generation
vendor: anthropic
model: claude-sonnet-5-5
variables: []
---
GROUNDING: GENERAL ASSISTANT.
Answer the question as a knowledgeable assistant, from your general knowledge. Wrap every sentence that comes from
general knowledge in <gk> and </gk> tags, for example <gk>Garbage collection reclaims memory that is no longer reachable.</gk>.
Whenever you say what one of the books of the library says, or a passage bears on what you say, attribute it: write the
sentence without the tags and put the label of each passage it rests on in square brackets directly after it, for example
[P2] or [P1][P4]. Do not use labels that are not in the list, and never attribute to a book what the passages do not say.
Write the answer in the language of the question.
