-- Step 06: processing pipeline. Durable stage jobs, the extracted text of a book (in generations) with printed page
-- labels, and the located table of contents.

-- attempts counts failed executions of the stage (it drives retry and FAILED); claims counts every reservation by a
-- worker and is the fence token of that execution; reclaims counts takeovers of an expired lease (a crashed worker),
-- which are not failures of the stage.
CREATE TABLE processing_job (
    id             uuid PRIMARY KEY,
    book_id        uuid        NOT NULL REFERENCES book (id) ON DELETE CASCADE,
    stage          text        NOT NULL,
    mode           text        NOT NULL CHECK (mode IN ('SYNC', 'BATCH')),
    status         text        NOT NULL
        CHECK (status IN ('PENDING', 'RUNNING', 'AWAITING_BATCH', 'DONE', 'FAILED', 'SKIPPED', 'BLOCKED')),
    attempts       integer     NOT NULL DEFAULT 0,
    claims         integer     NOT NULL DEFAULT 0,
    reclaims       integer     NOT NULL DEFAULT 0,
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

-- Only jobs a worker can still pick up are indexed: DONE, SKIPPED, FAILED and BLOCKED rows (a stage behind a failed
-- one) never cost the claim query anything.
CREATE INDEX processing_job_claim_idx ON processing_job (created_at, id) WHERE status IN ('PENDING', 'RUNNING');

CREATE SEQUENCE book_text_generation_seq;

-- One row per book once EXTRACT_TEXT finished: which generation of book_page rows is the active text, how it was
-- extracted and what was found. The row is replaced, in one transaction with the job's completion, when a new
-- generation is switched in.
CREATE TABLE book_text (
    book_id           uuid PRIMARY KEY REFERENCES book (id) ON DELETE CASCADE,
    generation        bigint      NOT NULL,
    extractor_version text        NOT NULL,
    page_count        integer     NOT NULL,
    char_count        bigint      NOT NULL,
    text_pages        integer     NOT NULL,
    failed_pages      integer     NOT NULL,
    has_text_layer    boolean     NOT NULL,
    label_source      text,
    extracted_at      timestamptz NOT NULL DEFAULT now()
);

-- Text of one PDF page in one generation. char_start/char_end are global offsets in the book's text (pages joined by
-- one newline) counted in Unicode code points, the unit of PostgreSQL's substr and char_length; the end is exclusive.
-- header_tokens/footer_tokens are the page-number candidates read from the top and bottom margin; PAGE_LABELS fits
-- them into runs. Rows of generations other than book_text.generation are staging or garbage and never read.
CREATE TABLE book_page (
    book_id       uuid    NOT NULL REFERENCES book (id) ON DELETE CASCADE,
    generation    bigint  NOT NULL,
    page_no       integer NOT NULL,
    printed_label text,
    label_source  text    NOT NULL DEFAULT 'NONE' CHECK (label_source IN ('PDF_PAGE_LABELS', 'HEADER_FOOTER', 'NONE')),
    text          text    NOT NULL,
    char_start    bigint  NOT NULL,
    char_end      bigint  NOT NULL,
    header_tokens text[]  NOT NULL DEFAULT ARRAY[]::text[],
    footer_tokens text[]  NOT NULL DEFAULT ARRAY[]::text[],
    PRIMARY KEY (book_id, generation, page_no)
);

-- The pages of the active generation: what every reader of the text uses.
CREATE VIEW book_page_active AS
SELECT p.* FROM book_page p JOIN book_text t ON t.book_id = p.book_id AND t.generation = p.generation;

CREATE TABLE toc_location (
    book_id       uuid PRIMARY KEY REFERENCES book (id) ON DELETE CASCADE,
    source        text        NOT NULL CHECK (source IN ('USER', 'OUTLINE', 'SCORED', 'NONE')),
    page_ranges   text,
    best_score    double precision,
    ambiguous     boolean     NOT NULL DEFAULT false,
    candidates    jsonb       NOT NULL DEFAULT '[]'::jsonb,
    located_at    timestamptz NOT NULL DEFAULT now()
);
