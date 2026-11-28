-- V101_1 repaired books without any model-sourced field. A book is IDENTIFIED only with an owner- or model-sourced
-- title, so the rest (a model answer with authors, publisher, ... but no title) go back to FALLBACK too; the values
-- the model gave stay. The owner can identify them again.
UPDATE book
SET identification_state = 'FALLBACK',
    identification_failure = 'The model returned no title (repaired: the book had no title from the model or the owner)',
    version = version + 1,
    updated_at = now()
WHERE identification_state = 'IDENTIFIED'
  AND title_source IN ('FILENAME', 'PDF_METADATA');

UPDATE book_card c
SET identification_state = b.identification_state
FROM book b
WHERE b.id = c.book_id AND c.identification_state <> b.identification_state;
