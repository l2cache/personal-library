-- Step 13: how much of a book's own text an answer may quote in a citation. FULL quotes the supporting passage as it
-- is, SHORT at most 400 characters of it, NONE nothing (the citation then says the excerpt is not permitted). The
-- default is SHORT for every book.
ALTER TABLE book ADD COLUMN excerpt_policy text NOT NULL DEFAULT 'SHORT';
ALTER TABLE book ADD CONSTRAINT book_excerpt_policy_check CHECK (excerpt_policy IN ('FULL', 'SHORT', 'NONE'));
