-- Step 10b: categories the model proposes for a book when no existing category fits. A proposal is never turned into a
-- category by itself: the owner accepts it (the category, and the subcategory under it, are created and the book is
-- assigned) or dismisses it (it is remembered, so the same path is not proposed again for that book).
CREATE TABLE category_suggestion (
    id              uuid PRIMARY KEY,
    book_id         uuid             NOT NULL REFERENCES book (id) ON DELETE CASCADE,
    parent_name     text,
    name            text             NOT NULL,
    -- the folded path "parent/name" (or "name" for a top-level proposal): one suggestion per book and path
    normalized_path text             NOT NULL,
    status          text             NOT NULL DEFAULT 'OPEN',
    llm_call_id     uuid,
    category_id     uuid             REFERENCES category (id) ON DELETE SET NULL,
    created_at      timestamptz      NOT NULL DEFAULT now(),
    resolved_at     timestamptz,
    CONSTRAINT category_suggestion_status_check CHECK (status IN ('OPEN', 'ACCEPTED', 'DISMISSED')),
    CONSTRAINT category_suggestion_book_path_key UNIQUE (book_id, normalized_path)
);

CREATE INDEX category_suggestion_status_idx ON category_suggestion (status, created_at);
