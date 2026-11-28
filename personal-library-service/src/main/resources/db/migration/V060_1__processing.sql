-- Step 06: processing pipeline. Durable stage jobs, the extracted text of a book with printed page labels, and the
-- located table of contents.

CREATE TABLE processing_job (
    id             uuid PRIMARY KEY,
    book_id        uuid        NOT NULL REFERENCES book (id) ON DELETE CASCADE,
    stage          text        NOT NULL,
    mode           text        NOT NULL CHECK (mode IN ('SYNC', 'BATCH')),
    status         text        NOT NULL
        CHECK (status IN ('PENDING', 'RUNNING', 'AWAITING_BATCH', 'DONE', 'FAILED', 'SKIPPED')),
    attempts       integer     NOT NULL DEFAULT 0,
    run_after      timestamptz NOT NULL DEFAULT now(),
    lease_owner    text,
    lease_until    timestamptz,
    model_batch_id uuid,
    error          text,
    summary        text,
    trace_id       uuid,
    created_at     timestamptz NOT NULL DEFAULT now(),
    updated_at     timestamptz NOT NULL DEFAULT now(),
    started_at     timestamptz,
    finished_at    timestamptz,
    UNIQUE (book_id, stage)
);

CREATE INDEX processing_job_claim_idx ON processing_job (created_at, id) WHERE status IN ('PENDING', 'RUNNING');

-- One row per book once EXTRACT_TEXT finished: how the text was extracted and what was found.
CREATE TABLE book_text (
    book_id           uuid PRIMARY KEY REFERENCES book (id) ON DELETE CASCADE,
    extractor_version text        NOT NULL,
    page_count        integer     NOT NULL,
    char_count        bigint      NOT NULL,
    text_pages        integer     NOT NULL,
    failed_pages      integer     NOT NULL,
    has_text_layer    boolean     NOT NULL,
    label_source      text,
    extracted_at      timestamptz NOT NULL DEFAULT now()
);

-- Text of one PDF page. char_start/char_end are global offsets in the book's text (pages joined by one newline), the
-- end is exclusive. header_token/footer_token are the page-number candidates read from the top and bottom margin;
-- PAGE_LABELS fits them into runs.
CREATE TABLE book_page (
    book_id       uuid    NOT NULL REFERENCES book (id) ON DELETE CASCADE,
    page_no       integer NOT NULL,
    printed_label text,
    label_source  text    NOT NULL DEFAULT 'NONE' CHECK (label_source IN ('PDF_PAGE_LABELS', 'HEADER_FOOTER', 'NONE')),
    text          text    NOT NULL,
    char_start    bigint  NOT NULL,
    char_end      bigint  NOT NULL,
    header_token  text,
    footer_token  text,
    PRIMARY KEY (book_id, page_no)
);

CREATE TABLE toc_location (
    book_id       uuid PRIMARY KEY REFERENCES book (id) ON DELETE CASCADE,
    source        text        NOT NULL CHECK (source IN ('USER', 'OUTLINE', 'SCORED', 'NONE')),
    page_ranges   text,
    best_score    double precision,
    ambiguous     boolean     NOT NULL DEFAULT false,
    candidates    jsonb       NOT NULL DEFAULT '[]'::jsonb,
    located_at    timestamptz NOT NULL DEFAULT now()
);
