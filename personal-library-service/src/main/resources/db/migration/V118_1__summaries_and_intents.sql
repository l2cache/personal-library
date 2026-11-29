-- Step 16: section summaries, the intent an exchange was asked with, and the owner's settings.

-- The summaries the SUMMARIZE stage makes: one per leaf section with enough text (LEAF), one per chapter that has
-- subsections (CHAPTER), one per book (BOOK). A summary names the chunks it rests on (supporting_chunk_ids; the chunk id
-- is kept while the chunk's text is, and no foreign key because chunks are replaced when a book is chunked again).
-- section_id has no foreign key either: the sections are replaced when the tree is rebuilt, and a summary whose input
-- text did not change is found again by input_hash and bound to the new section. text_generation is the generation of
-- the book text the offsets refer to; a reader serves only the rows of the generation the book has now.
CREATE TABLE section_summary (
    id                   uuid PRIMARY KEY,
    book_id              uuid        NOT NULL REFERENCES book (id) ON DELETE CASCADE,
    level                text        NOT NULL CHECK (level IN ('LEAF', 'CHAPTER', 'BOOK')),
    -- the outermost summarised unit of its branch: a chapter, or a leaf section that is not inside one
    top                  boolean     NOT NULL DEFAULT false,
    section_id           uuid,
    ordinal              integer,
    title                text        NOT NULL,
    heading_path         text        NOT NULL,
    char_start           bigint,
    char_end             bigint,
    text_generation      bigint      NOT NULL,
    summary              text        NOT NULL,
    supporting_chunk_ids uuid[]      NOT NULL DEFAULT ARRAY[]::uuid[],
    -- how many of the unit's chunks the model was given (a long section is sampled evenly) and how many it has
    chunks_given         integer     NOT NULL DEFAULT 0,
    chunks_total         integer     NOT NULL DEFAULT 0,
    -- hash of everything the call was given (prompt version, titles, chunk hashes or the summaries below)
    input_hash           text        NOT NULL,
    llm_call_id          uuid,
    model                text,
    created_at           timestamptz NOT NULL DEFAULT now(),
    CHECK ((level = 'BOOK') = (section_id IS NULL))
);

CREATE UNIQUE INDEX section_summary_section_idx ON section_summary (book_id, section_id) WHERE section_id IS NOT NULL;
CREATE UNIQUE INDEX section_summary_book_idx ON section_summary (book_id) WHERE level = 'BOOK';
CREATE INDEX section_summary_hash_idx ON section_summary (book_id, input_hash);
CREATE INDEX section_summary_range_idx ON section_summary (book_id, char_start) WHERE char_start IS NOT NULL;

-- The owner's settings (one row). language is the language explanations are written in ("German", "Español", "de").
CREATE TABLE user_settings (
    id         smallint    PRIMARY KEY CHECK (id = 1),
    language   text,
    updated_at timestamptz NOT NULL DEFAULT now()
);
INSERT INTO user_settings (id) VALUES (1);

-- What an exchange was asked with besides its settings: the intent-specific inputs (the problem of an APPLY question,
-- the language of an explanation, the routing that chose the intent). intent / intent_source are on the question and,
-- for the intent an answer was made with, on the answer too: another version of an answer can have another intent.
ALTER TABLE message ADD COLUMN intent_inputs jsonb;
ALTER TABLE message ADD CONSTRAINT message_intent_source_check
    CHECK (intent_source IS NULL OR intent_source IN ('USER', 'ROUTED'));
