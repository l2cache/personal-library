-- Step 07: the section tree of a book, the stored results of model calls made by the pipeline stages, the reference of
-- the contents-page decision on the located table of contents, the version of a stage, and the contents-derived
-- printed page labels.

-- The tree of a book as a whole: the generation of the extracted text (book_text.generation) its offsets refer to, and
-- the strategy that built it. A tree whose generation is not the active one is never served.
CREATE TABLE section_tree (
    book_id           uuid PRIMARY KEY REFERENCES book (id) ON DELETE CASCADE,
    text_generation   bigint      NOT NULL,
    extractor_version text        NOT NULL,
    source            text        NOT NULL CHECK (source IN ('TOC', 'OUTLINE', 'HEADINGS', 'SYNTHETIC')),
    built_at          timestamptz NOT NULL DEFAULT now()
);

-- One row per section, in document order (ordinal counts the sections of a book from 0 in pre-order, so a parent comes
-- before its children). level is the depth in the tree (1 = top). The page range and the character range are null when
-- the section's start could not be placed in the book (page_basis UNRESOLVED): a gap is stored, never guessed.
-- char_start/char_end are Unicode code point offsets in the book text, the end is exclusive; the range of a section
-- includes the ranges of its resolved descendants. A section whose page is known but whose heading was not found is
-- placed anyway (start_basis PAGE_START); one that cannot be told apart from an earlier section on the same page has
-- an empty range (start_basis SHARED). Every character of the book is in the own range of exactly one
-- section: text outside the listed entries has sections of its own (front matter, contents, back matter).
CREATE TABLE section (
    id                 uuid PRIMARY KEY,
    book_id            uuid    NOT NULL REFERENCES book (id) ON DELETE CASCADE,
    parent_id          uuid    REFERENCES section (id) ON DELETE CASCADE,
    ordinal            integer NOT NULL,
    level              integer NOT NULL CHECK (level >= 1),
    kind               text    NOT NULL
        CHECK (kind IN ('FRONT_MATTER', 'CONTENTS', 'PART', 'CHAPTER', 'SECTION', 'APPENDIX', 'BIBLIOGRAPHY',
                        'INDEX', 'GLOSSARY', 'BACK_MATTER')),
    kind_basis         text    NOT NULL CHECK (kind_basis IN ('DECISION', 'HEURISTIC', 'DEFAULT')),
    title              text    NOT NULL,
    printed_page_label text,
    pdf_page_start     integer,
    pdf_page_end       integer,
    char_start         bigint,
    char_end           bigint,
    source             text    NOT NULL CHECK (source IN ('TOC', 'OUTLINE', 'HEADINGS', 'SYNTHETIC')),
    page_basis         text    NOT NULL
        CHECK (page_basis IN ('LABEL', 'INTERPOLATED', 'OFFSET', 'OUTLINE', 'SCAN', 'HEADING', 'IMPLIED', 'SYNTHETIC',
                              'UNRESOLVED')),
    start_basis        text    NOT NULL
        CHECK (start_basis IN ('HEADING', 'POSITION', 'PAGE_START', 'SHARED', 'IMPLIED', 'NONE')),
    UNIQUE (book_id, ordinal),
    CHECK ((pdf_page_start IS NULL) = (char_start IS NULL) AND (pdf_page_end IS NULL) = (pdf_page_start IS NULL)
           AND (char_end IS NULL) = (char_start IS NULL))
);

CREATE INDEX section_parent_idx ON section (parent_id) WHERE parent_id IS NOT NULL;
-- Which section holds a character of the book (a passage, a citation): the last section starting at or before it.
CREATE INDEX section_book_char_idx ON section (book_id, char_start) WHERE char_start IS NOT NULL;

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

-- The version of the stage code that produced a finished job. A stage whose Stage.version() is higher than the stored
-- one runs again (with the stages behind it) the next time the book's jobs are queued.
ALTER TABLE processing_job ADD COLUMN stage_version integer NOT NULL DEFAULT 1;

-- Why a DONE job is degraded: it ended with a usable fallback result because a vendor call failed (null: it is not).
-- A degraded job is retried by the retry endpoint like a failed one.
ALTER TABLE processing_job ADD COLUMN degraded_reason text;

-- Printed labels derived from the table of contents (one fitted offset) are a label source of their own, so that a
-- better source (the PDF's labels, labels read from the page margins) replaces them.
ALTER TABLE book_page DROP CONSTRAINT book_page_label_source_check;
ALTER TABLE book_page ADD CONSTRAINT book_page_label_source_check
    CHECK (label_source IN ('PDF_PAGE_LABELS', 'HEADER_FOOTER', 'TOC_OFFSET', 'NONE'));
