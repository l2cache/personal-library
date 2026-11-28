---
id: processing/section-kind
version: 1
role: classification
vendor: typesafe
model: jev-1.14.0
variables: [title, outline, entries]
questions:
  kind:
    type: choice
    for-each: entries
    options:
      CHAPTER: A chapter of the main text of the book
      SECTION: A section or subsection inside a chapter
      PART: A group of chapters, such as "Part II" or a numbered book of the work
      FRONT_MATTER: Material before the main text, such as a preface, foreword, acknowledgements, introduction or the contents itself
      BACK_MATTER: Material after the main text, such as an index, bibliography, references, glossary, notes or about the author
      APPENDIX: An appendix or an annex
    accept-at: 0.6
    accept-at-by-vendor: { openai: 0.6 }
---
## State
Book: {{title}}

The entries of its table of contents, in order, with their numbers; indentation shows the level.
{{outline}}

## Question kind
What kind of part of the book is entry {{item.number}}, "{{item.title}}" (level {{item.level}})?
