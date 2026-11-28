-- Step 08: chunks cut along the section tree, embedding spaces, embeddings per space and the readiness of a book for
-- questions.

-- unaccent() is only STABLE; a generated column needs an immutable function. The dictionary is named explicitly, so
-- the result cannot change with the search path.
CREATE FUNCTION chunk_unaccent(p_text text) RETURNS text
    LANGUAGE sql IMMUTABLE PARALLEL SAFE STRICT
    AS $$ SELECT public.unaccent('public.unaccent'::regdictionary, p_text) $$;

-- The chunks of a book as a set: the text generation and the section tree they were cut from, and the chunking
-- settings (fingerprint). The set is replaced in one transaction by the CHUNK stage, so a reader sees the old chunks
-- or the new ones, never a mixture.
CREATE TABLE chunk_set (
    book_id         uuid PRIMARY KEY REFERENCES book (id) ON DELETE CASCADE,
    text_generation bigint      NOT NULL,
    tree_built_at   timestamptz NOT NULL,
    fingerprint     text        NOT NULL,
    chunk_count     integer     NOT NULL,
    token_count     bigint      NOT NULL,
    built_at        timestamptz NOT NULL DEFAULT now()
);

-- One chunk: contiguous text inside one section's own text. char_start..char_end are Unicode code point offsets in
-- the book text of the set's generation, end exclusive; core_start..char_end is the part that belongs to this chunk
-- alone (char_start..core_start repeats the end of the previous chunk of the same section text: the overlap), so the
-- cores of the chunks of a book never overlap. section_id has no foreign key on purpose: the sections of a book are
-- replaced when its tree is rebuilt, and the chunks (with their embeddings) must survive that when their text does;
-- the CHUNK stage then binds them to the new sections. The section's kind, title and the heading path are kept with
-- the chunk, so a result is explained without the section row. The id of a chunk is kept while its text is.
CREATE TABLE chunk (
    id            uuid PRIMARY KEY,
    book_id       uuid    NOT NULL REFERENCES book (id) ON DELETE CASCADE,
    ordinal       integer NOT NULL,
    section_id    uuid    NOT NULL,
    section_kind  text    NOT NULL
        CHECK (section_kind IN ('FRONT_MATTER', 'CONTENTS', 'PART', 'CHAPTER', 'SECTION', 'APPENDIX', 'BIBLIOGRAPHY',
                                'INDEX', 'GLOSSARY', 'BACK_MATTER')),
    section_title text    NOT NULL,
    heading_path  text    NOT NULL,
    char_start    bigint  NOT NULL,
    core_start    bigint  NOT NULL,
    char_end      bigint  NOT NULL,
    page_start    integer NOT NULL,
    page_end      integer NOT NULL,
    label_start   text,
    label_end     text,
    token_count   integer NOT NULL,
    text          text    NOT NULL,
    text_hash     text    NOT NULL,
    tsv           tsvector GENERATED ALWAYS AS (to_tsvector('simple', chunk_unaccent(text))) STORED,
    CHECK (char_start <= core_start AND core_start < char_end AND page_start <= page_end),
    CONSTRAINT chunk_book_ordinal_key UNIQUE (book_id, ordinal) DEFERRABLE INITIALLY DEFERRED
);

CREATE INDEX chunk_tsv_idx ON chunk USING gin (tsv);
CREATE INDEX chunk_book_core_idx ON chunk (book_id, core_start);
CREATE INDEX chunk_book_hash_idx ON chunk (book_id, text_hash);
CREATE INDEX chunk_section_idx ON chunk (section_id);

-- An embedding space is a vendor, a model and a vector size: vectors of different spaces are never compared. Exactly
-- one space is active (the one the configured embedding model resolves to); the others keep their vectors.
CREATE TABLE embedding_space (
    id         integer GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    key        text        NOT NULL UNIQUE,
    vendor     text        NOT NULL,
    model      text        NOT NULL,
    dimensions integer     NOT NULL CHECK (dimensions BETWEEN 2 AND 2000),
    status     text        NOT NULL CHECK (status IN ('ACTIVE', 'INACTIVE')),
    created_at timestamptz NOT NULL DEFAULT now()
);
CREATE UNIQUE INDEX embedding_space_one_active_idx ON embedding_space (status) WHERE status = 'ACTIVE';

-- The vector of a chunk in a space. The column has no fixed size because the spaces differ; every space gets a
-- partial HNSW index on the column cast to its size (created by EmbeddingSpaceRegistry, not here), and queries use the
-- same expression and the space id, so a query only ever sees the vectors of its own space.
CREATE TABLE chunk_embedding (
    chunk_id   uuid        NOT NULL REFERENCES chunk (id) ON DELETE CASCADE,
    space_id   integer     NOT NULL REFERENCES embedding_space (id),
    -- the chunk's book, repeated so that a scope is a condition on the vector index scan itself (see PassageSearch)
    book_id    uuid        NOT NULL,
    embedding  vector      NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (chunk_id, space_id)
);
CREATE INDEX chunk_embedding_space_idx ON chunk_embedding (space_id, book_id);

-- How much of a book is embedded in a space. A book is ready for questions in a space when every chunk of it is
-- embedded there (ready_at is set), and in no other case.
CREATE TABLE book_embedding_state (
    book_id         uuid        NOT NULL REFERENCES book (id) ON DELETE CASCADE,
    space_id        integer     NOT NULL REFERENCES embedding_space (id),
    embedded_chunks integer     NOT NULL,
    total_chunks    integer     NOT NULL,
    ready_at        timestamptz,
    updated_at      timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (book_id, space_id),
    CHECK ((ready_at IS NOT NULL) = (embedded_chunks = total_chunks AND total_chunks > 0))
);

-- What the catalog shows: the book can be used for questions in the space named here (written by processing through
-- catalog.IndexingProgress, and copied to the grid card).
CREATE TABLE book_question_readiness (
    book_id    uuid PRIMARY KEY REFERENCES book (id) ON DELETE CASCADE,
    space_key  text        NOT NULL,
    ready_at   timestamptz NOT NULL
);

ALTER TABLE book_card
    ADD COLUMN questions_ready_at timestamptz,
    ADD COLUMN questions_space    text;
