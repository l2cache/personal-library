-- Step 04: catalog-ready processing. Identification fields with provenance, indexing plan, readiness, authors,
-- tags, cover images and the Modulith event publication registry.

ALTER TABLE book
    ADD COLUMN title            text,
    ADD COLUMN title_source     text,
    ADD COLUMN subtitle         text,
    ADD COLUMN subtitle_source  text,
    ADD COLUMN edition          text,
    ADD COLUMN edition_source   text,
    ADD COLUMN publisher        text,
    ADD COLUMN publisher_source text,
    ADD COLUMN publication_year integer,
    ADD COLUMN year_source      text,
    ADD COLUMN isbn             text,
    ADD COLUMN isbn_source      text,
    ADD COLUMN language         text,
    ADD COLUMN language_source  text,
    ADD COLUMN description      text,
    ADD COLUMN description_source text,
    ADD COLUMN authors_source   text,
    ADD COLUMN indexing_mode    text NOT NULL DEFAULT 'SYNC',
    ADD COLUMN toc_pages        text,
    ADD COLUMN catalog_ready_at timestamptz;

-- Books of earlier steps (no identification yet) are catalogued by their file name.
UPDATE book
SET title = regexp_replace(original_filename, '\.pdf$', '', 'i'),
    title_source = 'FILENAME',
    catalog_ready_at = created_at;

ALTER TABLE book ALTER COLUMN title SET NOT NULL, ALTER COLUMN title_source SET NOT NULL;

CREATE INDEX book_catalog_ready_idx ON book (catalog_ready_at DESC) WHERE catalog_ready_at IS NOT NULL;

CREATE TABLE author (
    id              uuid PRIMARY KEY,
    name            text        NOT NULL,
    normalized_name text        NOT NULL UNIQUE,
    sort_key        text        NOT NULL,
    version         bigint      NOT NULL DEFAULT 0,
    created_at      timestamptz NOT NULL DEFAULT now(),
    updated_at      timestamptz NOT NULL DEFAULT now()
);

CREATE TABLE book_author (
    book_id   uuid    NOT NULL REFERENCES book (id) ON DELETE CASCADE,
    ordinal  integer NOT NULL,
    author_id uuid    NOT NULL REFERENCES author (id),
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
    PRIMARY KEY (book_id, tag_id, source)
);

CREATE INDEX book_tag_tag_idx ON book_tag (tag_id);

-- Covers are durable data: the cache is disposable, these rows are not.
CREATE TABLE book_image (
    book_id      uuid    NOT NULL REFERENCES book (id) ON DELETE CASCADE,
    kind         text    NOT NULL,
    content_type text    NOT NULL,
    width        integer NOT NULL,
    height       integer NOT NULL,
    data         bytea   NOT NULL,
    PRIMARY KEY (book_id, kind)
);

-- Read model of the catalog grid.
CREATE VIEW book_card AS
SELECT b.id,
       b.title,
       b.original_filename,
       b.page_count,
       b.indexing_status,
       b.catalog_ready_at,
       b.created_at,
       EXISTS (SELECT 1 FROM book_image i WHERE i.book_id = b.id AND i.kind = 'COVER') AS has_cover,
       COALESCE((SELECT array_agg(a.name ORDER BY ba.ordinal)
                 FROM book_author ba JOIN author a ON a.id = ba.author_id
                 WHERE ba.book_id = b.id), ARRAY[]::text[]) AS authors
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
