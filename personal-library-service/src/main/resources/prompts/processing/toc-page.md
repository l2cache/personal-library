---
id: processing/toc-page
version: 1
role: classification
vendor: typesafe
model: jev-1.14.0
variables: [pages]
questions:
  isContents:
    type: yes-no
    for-each: pages
    criteria:
      yes: The page lists the chapters or sections of the book together with the page on which each one starts.
      no: The page is ordinary text, an index, a list of figures or tables, a bibliography or anything else.
    accept-at: 0.6
    accept-at-by-vendor: { openai: 0.65 }
    reject-at: 0.3
    reject-at-by-vendor: { openai: 0.3 }
  continuesContents:
    type: yes-no
    for-each: pages
    criteria:
      yes: The page is a further page of a table of contents that began on an earlier page, with or without a heading.
      no: The page is not a continuation of a table of contents.
    accept-at: 0.6
    accept-at-by-vendor: { openai: 0.65 }
    reject-at: 0.3
    reject-at-by-vendor: { openai: 0.3 }
---
## State
These are pages from the front or the back of a book. Each starts with a line "=== Page N ===" that gives its PDF page number.
{{#pages}}

=== Page {{number}} ===
{{text}}
{{/pages}}

## Question isContents
Is page {{item.number}} a page of the book's table of contents, the list of its chapters and sections with their page numbers?

## Question continuesContents
Does page {{item.number}} continue a table of contents that started on an earlier page?
