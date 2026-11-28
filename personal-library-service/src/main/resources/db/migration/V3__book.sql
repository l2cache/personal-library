CREATE TABLE book (
    id                uuid PRIMARY KEY,
    pdf_blob_id       uuid        NOT NULL UNIQUE REFERENCES pdf_blob (id),
    original_filename text        NOT NULL,
    page_count        integer     NOT NULL CHECK (page_count >= 1),
    indexing_status   text        NOT NULL DEFAULT 'PENDING',
    created_at        timestamptz NOT NULL DEFAULT now(),
    updated_at        timestamptz NOT NULL DEFAULT now()
);

CREATE INDEX book_created_at_idx ON book (created_at DESC);
