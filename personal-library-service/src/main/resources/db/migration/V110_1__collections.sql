-- Step 11: collections. A MANUAL collection is an ordered set of books; a SMART collection stores catalog criteria
-- (the JSON form of CatalogCriteria) and its membership is evaluated when it is read, never stored.
CREATE TABLE collection (
    id              uuid PRIMARY KEY,
    kind            text        NOT NULL,
    name            text        NOT NULL,
    normalized_name text        NOT NULL,
    description     text,
    criteria        jsonb,
    version         bigint      NOT NULL DEFAULT 0,
    created_at      timestamptz NOT NULL DEFAULT now(),
    updated_at      timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT collection_kind_check CHECK (kind IN ('MANUAL', 'SMART')),
    CONSTRAINT collection_criteria_check CHECK ((kind = 'SMART') = (criteria IS NOT NULL))
);

CREATE UNIQUE INDEX collection_normalized_name_idx ON collection (normalized_name);

-- Positions of one collection are 0, 1, 2, ... without gaps (kept by CollectionService).
CREATE TABLE collection_book (
    collection_id uuid        NOT NULL REFERENCES collection (id) ON DELETE CASCADE,
    book_id       uuid        NOT NULL REFERENCES book (id) ON DELETE CASCADE,
    position      integer     NOT NULL,
    added_at      timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (collection_id, book_id),
    CONSTRAINT collection_book_position_check CHECK (position >= 0)
);

CREATE INDEX collection_book_position_idx ON collection_book (collection_id, position);
-- which collections hold a book (the add-to-collection menu)
CREATE INDEX collection_book_book_idx ON collection_book (book_id);
