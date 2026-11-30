-- Step 18: the knowledge graph (concepts, mentions, relations), the works a book references, the overlap of books and
-- sections, and the readiness of a book for discovery.

-- What the EXTRACT_KNOWLEDGE stage read: one row per part of the book (a run of consecutive chunks, cut at section
-- boundaries when it can). status DONE: the model's answer is in result (concepts with their mentions, relations,
-- references; every place is a chunk id and a position inside the chunk, so the answer survives a change of the text
-- generation that leaves the chunk's text alone). GAP: the model gave no usable answer in its attempts, SKIPPED: the part
-- was not asked on purpose (a book has at most so many parts; the rest are spread evenly, or the part is too small).
-- input_hash is the hash of everything the call is given, so an unchanged part is never asked again.
CREATE TABLE knowledge_extraction (
    id                  uuid PRIMARY KEY,
    book_id             uuid        NOT NULL REFERENCES book (id) ON DELETE CASCADE,
    ordinal             integer     NOT NULL,
    status              text        NOT NULL CHECK (status IN ('DONE', 'GAP', 'SKIPPED')),
    reason              text,
    title               text        NOT NULL,
    heading_path        text        NOT NULL,
    first_chunk_ordinal integer     NOT NULL,
    last_chunk_ordinal  integer     NOT NULL,
    chunk_count         integer     NOT NULL,
    chars               integer     NOT NULL,
    text_generation     bigint      NOT NULL,
    input_hash          text        NOT NULL,
    attempts            integer     NOT NULL DEFAULT 0,
    result              jsonb,
    llm_call_id         uuid,
    model               text,
    created_at          timestamptz NOT NULL DEFAULT now(),
    updated_at          timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT knowledge_extraction_hash_key UNIQUE (book_id, input_hash),
    CHECK ((status = 'DONE') = (result IS NOT NULL))
);
CREATE INDEX knowledge_extraction_book_idx ON knowledge_extraction (book_id, ordinal);

-- A concept of the library: one per meaning, whichever books name it. normalized_name is unique; every other name a book
-- uses for it is an alias.
CREATE TABLE concept (
    id              uuid PRIMARY KEY,
    name            text        NOT NULL,
    normalized_name text        NOT NULL UNIQUE,
    description     text,
    created_at      timestamptz NOT NULL DEFAULT now()
);

CREATE TABLE concept_alias (
    concept_id       uuid NOT NULL REFERENCES concept (id) ON DELETE CASCADE,
    alias            text NOT NULL,
    normalized_alias text NOT NULL,
    PRIMARY KEY (concept_id, normalized_alias)
);
CREATE INDEX concept_alias_normalized_idx ON concept_alias (normalized_alias);

-- The vector of "name - description" of a concept in an embedding space (no fixed size: spaces differ, like
-- chunk_embedding); the nearest existing concepts of a new one are its shortlist.
CREATE TABLE concept_embedding (
    concept_id uuid        NOT NULL REFERENCES concept (id) ON DELETE CASCADE,
    space_id   integer     NOT NULL REFERENCES embedding_space (id),
    text_hash  text        NOT NULL,
    embedding  vector      NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (concept_id, space_id)
);

-- Where a book speaks of a concept, and what its author says there (the statement, in the extractor's words, is what the
-- positions of authors are compared by). chunk_id has no foreign key (chunks are replaced when a book is chunked again;
-- LINK_KNOWLEDGE writes the mentions of a book anew then); char_start/char_end are code point offsets in the book text
-- of text_generation, end exclusive.
CREATE TABLE concept_mention (
    id              uuid PRIMARY KEY,
    concept_id      uuid        NOT NULL REFERENCES concept (id) ON DELETE CASCADE,
    book_id         uuid        NOT NULL REFERENCES book (id) ON DELETE CASCADE,
    chunk_id        uuid        NOT NULL,
    section_id      uuid,
    kind            text        NOT NULL CHECK (kind IN ('DEFINES', 'EXPLAINS', 'APPLIES', 'CRITIQUES', 'MENTIONS')),
    statement       text        NOT NULL,
    text_generation bigint      NOT NULL,
    char_start      bigint      NOT NULL,
    char_end        bigint      NOT NULL,
    pdf_page        integer     NOT NULL,
    created_at      timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX concept_mention_concept_idx ON concept_mention (concept_id, book_id);
CREATE INDEX concept_mention_book_idx ON concept_mention (book_id);
CREATE INDEX concept_mention_chunk_idx ON concept_mention (chunk_id);

CREATE TABLE concept_relation (
    id                uuid PRIMARY KEY,
    from_concept_id   uuid        NOT NULL REFERENCES concept (id) ON DELETE CASCADE,
    to_concept_id     uuid        NOT NULL REFERENCES concept (id) ON DELETE CASCADE,
    type              text        NOT NULL CHECK (type IN ('PREREQUISITE_OF', 'ALTERNATIVE_TO', 'PART_OF', 'CONTRASTS_WITH')),
    book_id           uuid        NOT NULL REFERENCES book (id) ON DELETE CASCADE,
    evidence_chunk_id uuid        NOT NULL,
    -- how many parts of the book gave this relation
    support           integer     NOT NULL DEFAULT 1,
    created_at        timestamptz NOT NULL DEFAULT now(),
    CHECK (from_concept_id <> to_concept_id),
    CONSTRAINT concept_relation_key UNIQUE (book_id, from_concept_id, to_concept_id, type)
);
CREATE INDEX concept_relation_to_idx ON concept_relation (to_concept_id);
CREATE INDEX concept_relation_from_idx ON concept_relation (from_concept_id);

-- What LINK_KNOWLEDGE decided for each concept name a book uses (and so what it asks no model about again): the concept
-- it is, how that was found (EXACT: the name or an alias is a concept already; MERGED: the decision named an existing
-- concept; NEW: a concept of its own, because nothing was near or the decision said so; NEW_UNSURE: the decision was not
-- sure enough, or gave no answer), and the shortlist it was asked with.
CREATE TABLE book_concept_link (
    book_id         uuid        NOT NULL REFERENCES book (id) ON DELETE CASCADE,
    normalized_name text        NOT NULL,
    name            text        NOT NULL,
    concept_id      uuid        NOT NULL REFERENCES concept (id) ON DELETE CASCADE,
    how             text        NOT NULL CHECK (how IN ('EXACT', 'MERGED', 'NEW', 'NEW_UNSURE')),
    confidence      double precision,
    input_hash      text        NOT NULL,
    shortlist       jsonb       NOT NULL DEFAULT '[]'::jsonb,
    llm_call_id     uuid,
    created_at      timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (book_id, normalized_name)
);
CREATE INDEX book_concept_link_concept_idx ON book_concept_link (concept_id);

-- A work the author of a book refers to, once per work (title and first author) however often it is mentioned. When the
-- work is a book of the library, resolved_book_id says which (resolution RESOLVED; the id goes null when that book is
-- removed, and the reference is decided again as soon as its candidates differ); NONE: the decision found none of the
-- candidates; UNDECIDED: no candidate, or no answer. candidates_hash is the hash of the candidates the decision was asked
-- with, so the question is asked again only when a book that could be the work arrives.
CREATE TABLE work_reference (
    id               uuid PRIMARY KEY,
    citing_book_id   uuid        NOT NULL REFERENCES book (id) ON DELETE CASCADE,
    normalized_key   text        NOT NULL,
    title            text        NOT NULL,
    authors          text[]      NOT NULL DEFAULT ARRAY[]::text[],
    year             integer,
    raw_text         text        NOT NULL,
    resolution       text        NOT NULL CHECK (resolution IN ('RESOLVED', 'NONE', 'UNDECIDED')),
    resolved_book_id uuid        REFERENCES book (id) ON DELETE SET NULL,
    confidence       double precision,
    candidates_hash  text,
    llm_call_id      uuid,
    created_at       timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT work_reference_key UNIQUE (citing_book_id, normalized_key)
);
CREATE INDEX work_reference_resolved_idx ON work_reference (resolved_book_id);

-- Where the author mentions the work. exact: the quote was found in the chunk, so [char_start, char_end) is the mention;
-- otherwise it is the chunk the model pointed at (the whole of its own text).
CREATE TABLE work_reference_mention (
    id                uuid PRIMARY KEY,
    work_reference_id uuid    NOT NULL REFERENCES work_reference (id) ON DELETE CASCADE,
    chunk_id          uuid    NOT NULL,
    text_generation   bigint  NOT NULL,
    char_start        bigint  NOT NULL,
    char_end          bigint  NOT NULL,
    pdf_page          integer NOT NULL,
    quote             text    NOT NULL,
    exact             boolean NOT NULL
);
CREATE INDEX work_reference_mention_idx ON work_reference_mention (work_reference_id, char_start);

-- Books that share content. The pair is stored once (book_a < book_b). score: the larger of the two shares of the
-- sections that overlap the other book (0..1); shared_ratio_a: the share of book A's text that lies in the sections that
-- overlap B, shared_ratio_b the same for B.
CREATE TABLE book_overlap (
    book_a          uuid             NOT NULL REFERENCES book (id) ON DELETE CASCADE,
    book_b          uuid             NOT NULL REFERENCES book (id) ON DELETE CASCADE,
    space_id        integer          NOT NULL REFERENCES embedding_space (id),
    score           double precision NOT NULL,
    shared_ratio_a  double precision NOT NULL,
    shared_ratio_b  double precision NOT NULL,
    section_pairs   integer          NOT NULL,
    generation_a    bigint           NOT NULL,
    generation_b    bigint           NOT NULL,
    computed_at     timestamptz      NOT NULL DEFAULT now(),
    PRIMARY KEY (book_a, book_b),
    CHECK (book_a < book_b)
);
CREATE INDEX book_overlap_b_idx ON book_overlap (book_b);

-- Two sections that say much of the same, confirmed by the section-overlap decision. level is the rubric level it
-- reached (overlapping or near-duplicate); similarity the mean vector similarity of the chunk pairs that brought the
-- sections together; topic_label the shared concept the sections are about (topic_concept_id) or, when the decision named
-- none, the headings.
CREATE TABLE section_overlap (
    id                uuid PRIMARY KEY,
    book_a            uuid             NOT NULL REFERENCES book (id) ON DELETE CASCADE,
    book_b            uuid             NOT NULL REFERENCES book (id) ON DELETE CASCADE,
    section_a         uuid             NOT NULL,
    section_b         uuid             NOT NULL,
    title_a           text             NOT NULL,
    title_b           text             NOT NULL,
    heading_path_a    text             NOT NULL,
    heading_path_b    text             NOT NULL,
    char_start_a      bigint           NOT NULL,
    char_end_a        bigint           NOT NULL,
    char_start_b      bigint           NOT NULL,
    char_end_b        bigint           NOT NULL,
    pdf_page_a        integer          NOT NULL,
    pdf_page_b        integer          NOT NULL,
    level             text             NOT NULL,
    score             double precision NOT NULL,
    similarity        double precision NOT NULL,
    topic_label       text             NOT NULL,
    topic_concept_id  uuid             REFERENCES concept (id) ON DELETE SET NULL,
    sample_pairs      jsonb            NOT NULL DEFAULT '[]'::jsonb,
    created_at        timestamptz      NOT NULL DEFAULT now(),
    CHECK (book_a < book_b)
);
CREATE INDEX section_overlap_pair_idx ON section_overlap (book_a, book_b);
CREATE INDEX section_overlap_b_idx ON section_overlap (book_b);

-- What the section-overlap decision said of a pair of passages, kept whatever it said (a pair below the level is not in
-- section_overlap, and is not asked about again while neither passage changes). input_hash: the texts, the options and
-- the file's revision.
CREATE TABLE overlap_check (
    input_hash  text             PRIMARY KEY,
    book_a      uuid             NOT NULL REFERENCES book (id) ON DELETE CASCADE,
    book_b      uuid             NOT NULL REFERENCES book (id) ON DELETE CASCADE,
    level       text,
    score       double precision,
    accepted    boolean          NOT NULL,
    topic       text,
    llm_call_id uuid,
    created_at  timestamptz      NOT NULL DEFAULT now()
);
CREATE INDEX overlap_check_book_a_idx ON overlap_check (book_a);
CREATE INDEX overlap_check_book_b_idx ON overlap_check (book_b);

-- A book is ready for discovery when its concepts, references and overlaps are computed against the library as it is,
-- on the text of text_generation, in the embedding space space_key. Written by the OVERLAP stage through
-- catalog.IndexingProgress, removed when the book is no longer ready for questions.
CREATE TABLE book_discovery_readiness (
    book_id         uuid        PRIMARY KEY REFERENCES book (id) ON DELETE CASCADE,
    space_key       text        NOT NULL,
    text_generation bigint      NOT NULL,
    ready_at        timestamptz NOT NULL
);

ALTER TABLE book_card ADD COLUMN discovery_ready_at timestamptz;
