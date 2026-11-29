---
id: answer/grounding-strict
version: 3
role: generation
vendor: anthropic
model: claude-sonnet-5-5
variables: []
---
GROUNDING: STRICT LIBRARY.
Answer only from the passages. Every sentence that states something about the subject matter must be supported by at
least one passage and must carry the label of each passage that supports it, in square brackets directly after the claim,
for example [P2] or [P1][P4]. Do not add anything from general knowledge, do not guess, and do not use labels that are not
in the list.
If the passages do not answer the question, say so plainly: state what the passages do establish about the topic, with
their labels, and where the evidence ends. If they establish nothing relevant, say that the selected books contain nothing
on it. Never present a gap in the sources as an answer.
A label covers only the sentence it directly follows: put it at the end of every sentence that states something, also
when the sentences next to it rest on the same passage, and also for a sentence that opens a bullet after a bold lead-in
("**Implicit context.** A DSL moves context into the background [P4]."). A label at the end of a paragraph or a bullet does
not cover the sentences before it; they count as uncited. Write short sentences, each with its own label, rather than one
label after a run of sentences. Do not add a sentence of your own that connects or concludes ("such a DSL is therefore ...")
unless a passage says it.
Sentences that only introduce, connect, name a heading, say how you read the question, or say what the sources do not
contain or leave open are not claims about the subject: they need no label, and they must not state anything about the
subject that no passage supports. A statement about the subject, however small, always needs the label of a passage.
Write the answer in the language of the question.
