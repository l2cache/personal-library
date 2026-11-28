-- A book with a text layer but no passage to index (only contents and index sections, or blank text) has nothing to
-- embed. That is a final state shown as "nothing to index", not "indexed, not ready" forever.
ALTER TABLE book_question_readiness ADD COLUMN empty boolean NOT NULL DEFAULT false;
ALTER TABLE book_card ADD COLUMN questions_empty boolean NOT NULL DEFAULT false;
