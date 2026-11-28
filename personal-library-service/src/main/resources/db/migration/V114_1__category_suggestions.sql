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

-- A suggestion the owner never wants to see again, for any book: "Never suggest this category". The folded path.
CREATE TABLE category_suggestion_ban (
    normalized_path text        PRIMARY KEY,
    created_at      timestamptz NOT NULL DEFAULT now()
);

-- A tag the owner deleted from the vocabulary: the model does not create it again (folded name). The owner lifts the
-- mark by creating the tag again.
CREATE TABLE tag_tombstone (
    normalized_name text        PRIMARY KEY,
    deleted_at      timestamptz NOT NULL DEFAULT now()
);

-- Whether the owner did something with a tag the model introduced (renamed it, described it): such a tag is never
-- removed when the model stops assigning it. Tags in a collection's criteria are protected by their reference.
ALTER TABLE tag ADD COLUMN owner_touched boolean NOT NULL DEFAULT false;

-- The vector of "name - description" of a tag in an embedding space, to find the tags that are close in meaning to a
-- book (the mean of its chunk vectors) without asking a model about every tag of the library. Cached per text.
CREATE TABLE tag_embedding (
    tag_id     uuid        NOT NULL REFERENCES tag (id) ON DELETE CASCADE,
    space_id   integer     NOT NULL REFERENCES embedding_space (id),
    text_hash  text        NOT NULL,
    embedding  vector      NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (tag_id, space_id)
);
