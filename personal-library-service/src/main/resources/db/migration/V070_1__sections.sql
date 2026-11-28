-- Step 07: the section tree of a book, the stored results of model calls made by the pipeline stages, and the
-- reference of the contents-page decision on the located table of contents.

-- One row per section, in document order (ordinal counts the sections of a book from 0 in pre-order, so a parent comes
-- before its children). level is the depth in the tree (1 = top). The page range and the character range are null when
-- the section's start could not be placed in the book (page_basis UNRESOLVED): a gap is stored, never guessed.
-- char_start/char_end are Unicode code point offsets in the book text, the end is exclusive; the range of a section
-- includes the ranges of its children.
CREATE TABLE section (
    id                 uuid PRIMARY KEY,
    book_id            uuid    NOT NULL REFERENCES book (id) ON DELETE CASCADE,
    parent_id          uuid    REFERENCES section (id) ON DELETE CASCADE,
    ordinal            integer NOT NULL,
    level              integer NOT NULL CHECK (level >= 1),
    kind               text    NOT NULL
        CHECK (kind IN ('CHAPTER', 'SECTION', 'PART', 'FRONT_MATTER', 'BACK_MATTER', 'APPENDIX')),
    kind_basis         text    NOT NULL CHECK (kind_basis IN ('DECISION', 'HEURISTIC', 'DEFAULT')),
    title              text    NOT NULL,
    printed_page_label text,
    pdf_page_start     integer,
    pdf_page_end       integer,
    char_start         bigint,
    char_end           bigint,
    source             text    NOT NULL CHECK (source IN ('TOC', 'OUTLINE', 'HEADINGS', 'SYNTHETIC')),
    page_basis         text    NOT NULL
        CHECK (page_basis IN ('LABEL', 'OFFSET', 'OUTLINE', 'HEADING', 'SYNTHETIC', 'UNRESOLVED')),
    UNIQUE (book_id, ordinal),
    CHECK ((pdf_page_start IS NULL) = (char_start IS NULL) AND (pdf_page_end IS NULL) = (char_end IS NULL)
           AND (pdf_page_start IS NULL) = (pdf_page_end IS NULL))
);

CREATE INDEX section_parent_idx ON section (parent_id) WHERE parent_id IS NOT NULL;

-- The answer of one model call of a stage, kept with a hash of what the call was given (the prompt revision and the
-- text). A stage that runs again with the same hash reuses the answer instead of paying for the call again; a
-- different hash (another prompt revision, other text) calls again and replaces the row.
CREATE TABLE stage_model_result (
    book_id     uuid        NOT NULL REFERENCES book (id) ON DELETE CASCADE,
    stage       text        NOT NULL,
    purpose     text        NOT NULL,
    input_hash  text        NOT NULL,
    result      jsonb       NOT NULL,
    llm_call_id uuid,
    created_at  timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (book_id, stage, purpose)
);

-- The llm_call row of the decision that chose the contents pages among ambiguous candidates (null: not needed).
ALTER TABLE toc_location ADD COLUMN decision_call_id uuid;
