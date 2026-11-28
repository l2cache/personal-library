-- Step 04: catalog-ready processing. Identification fields with provenance, indexing plan, readiness, authors,
-- tags, cover images, the book_card read model and the Modulith event publication registry.

ALTER TABLE book
    ADD COLUMN title              text,
    ADD COLUMN title_source       text,
    ADD COLUMN subtitle           text,
    ADD COLUMN subtitle_source    text,
    ADD COLUMN edition            text,
    ADD COLUMN edition_source     text,
    ADD COLUMN publisher          text,
    ADD COLUMN publisher_source   text,
    ADD COLUMN published_year     integer,
    ADD COLUMN year_source        text,
    ADD COLUMN isbn               text,
    ADD COLUMN isbn_source        text,
    ADD COLUMN language           text,
    ADD COLUMN language_source    text,
    ADD COLUMN description        text,
    ADD COLUMN description_source text,
    ADD COLUMN authors_source     text,
    ADD COLUMN pdf_info           jsonb,
    ADD COLUMN indexing_mode      text NOT NULL DEFAULT 'SYNC',
    ADD COLUMN toc_page_ranges    text,
    ADD COLUMN identification_state      text NOT NULL DEFAULT 'PENDING',
    ADD COLUMN identification_failure    text,
    ADD COLUMN identification_call_id    uuid,
    ADD COLUMN catalog_ready_at   timestamptz;

-- Books of earlier steps (no identification yet) are catalogued by their file name; their identification state says
-- so and can be retried.
UPDATE book
SET title = regexp_replace(original_filename, '\.pdf$', '', 'i'),
    title_source = 'FILENAME',
    identification_state = 'FALLBACK',
    identification_failure = 'Catalogued before identification existed',
    catalog_ready_at = created_at;

ALTER TABLE book
    ALTER COLUMN title SET NOT NULL,
    ALTER COLUMN title_source SET NOT NULL,
    ADD CONSTRAINT book_indexing_mode_check CHECK (indexing_mode IN ('SYNC', 'BATCH')),
    ADD CONSTRAINT book_identification_state_check
        CHECK (identification_state IN ('PENDING', 'IDENTIFIED', 'FALLBACK', 'SUPPLIED')),
    ADD CONSTRAINT book_field_source_check CHECK (
        title_source IN ('USER', 'PDF_METADATA', 'MODEL', 'FILENAME')
        AND coalesce(subtitle_source, 'USER') IN ('USER', 'PDF_METADATA', 'MODEL', 'FILENAME')
        AND coalesce(authors_source, 'USER') IN ('USER', 'PDF_METADATA', 'MODEL', 'FILENAME')),
    -- a book is catalog-ready exactly when its identification is no longer pending
    ADD CONSTRAINT book_ready_iff_identified CHECK ((identification_state = 'PENDING') = (catalog_ready_at IS NULL));

CREATE INDEX book_pending_identification_idx ON book (created_at) WHERE catalog_ready_at IS NULL;

CREATE TABLE author (
    id              uuid PRIMARY KEY,
    display_name    text        NOT NULL,
    sort_name       text        NOT NULL,
    normalized_name text        NOT NULL UNIQUE,
    version         bigint      NOT NULL DEFAULT 0,
    created_at      timestamptz NOT NULL DEFAULT now(),
    updated_at      timestamptz NOT NULL DEFAULT now()
);

CREATE TABLE book_author (
    book_id   uuid    NOT NULL REFERENCES book (id) ON DELETE CASCADE,
    ordinal   integer NOT NULL,
    author_id uuid    NOT NULL REFERENCES author (id),
    role      text    NOT NULL DEFAULT 'AUTHOR',
    PRIMARY KEY (book_id, ordinal)
);

CREATE INDEX book_author_author_idx ON book_author (author_id);

CREATE TABLE tag (
    id              uuid PRIMARY KEY,
    name            text        NOT NULL,
    normalized_name text        NOT NULL UNIQUE,
    description     text,
    origin          text        NOT NULL,
    version         bigint      NOT NULL DEFAULT 0,
    created_at      timestamptz NOT NULL DEFAULT now(),
    updated_at      timestamptz NOT NULL DEFAULT now()
);

CREATE TABLE book_tag (
    book_id          uuid             NOT NULL REFERENCES book (id) ON DELETE CASCADE,
    tag_id           uuid             NOT NULL REFERENCES tag (id),
    source           text             NOT NULL,
    confidence       double precision,
    rejected_by_user boolean          NOT NULL DEFAULT false,
    llm_call_id      uuid,
    PRIMARY KEY (book_id, tag_id, source),
    CONSTRAINT book_tag_source_check CHECK (source IN ('USER', 'MODEL'))
);

CREATE INDEX book_tag_tag_idx ON book_tag (tag_id);

-- Covers are durable data: the cache is disposable, these rows are not. A row never changes once written, which is
-- why its id serves as a strong ETag.
CREATE TABLE book_image (
    id         uuid PRIMARY KEY,
    book_id    uuid    NOT NULL REFERENCES book (id) ON DELETE CASCADE,
    kind       text    NOT NULL CHECK (kind IN ('COVER', 'THUMB')),
    media_type text    NOT NULL,
    width      integer NOT NULL,
    height     integer NOT NULL,
    bytes      bytea   NOT NULL,
    UNIQUE (book_id, kind)
);

-- Denormalised read model of the catalog grid, one row per catalog-ready book, kept current by the catalog module
-- (BookCardProjector) in the transaction that changes the book.
CREATE TABLE book_card (
    book_id              uuid PRIMARY KEY REFERENCES book (id) ON DELETE CASCADE,
    title                text        NOT NULL,
    authors              text[]      NOT NULL DEFAULT ARRAY[]::text[],
    original_filename    text        NOT NULL,
    page_count           integer     NOT NULL,
    status               text        NOT NULL,
    identification_state text        NOT NULL,
    has_cover            boolean     NOT NULL,
    catalog_ready_at     timestamptz NOT NULL,
    created_at           timestamptz NOT NULL
);

CREATE INDEX book_card_order_idx ON book_card (created_at DESC, book_id DESC);

INSERT INTO book_card (book_id, title, authors, original_filename, page_count, status, identification_state,
                       has_cover, catalog_ready_at, created_at)
SELECT b.id, b.title, ARRAY[]::text[], b.original_filename, b.page_count, b.indexing_status,
       b.identification_state, false, b.catalog_ready_at, b.created_at
FROM book b
WHERE b.catalog_ready_at IS NOT NULL;

-- Modulith event publication registry (schema v2 of spring-modulith-events-jdbc).
CREATE TABLE IF NOT EXISTS event_publication (
    id                     uuid                     NOT NULL,
    listener_id            text                     NOT NULL,
    event_type             text                     NOT NULL,
    serialized_event       text                     NOT NULL,
    publication_date       timestamp with time zone NOT NULL,
    completion_date        timestamp with time zone,
    status                 text,
    completion_attempts    integer,
    last_resubmission_date timestamp with time zone,
    PRIMARY KEY (id)
);
CREATE INDEX IF NOT EXISTS event_publication_serialized_event_hash_idx ON event_publication USING hash (serialized_event);
CREATE INDEX IF NOT EXISTS event_publication_by_completion_date_idx ON event_publication (completion_date);
