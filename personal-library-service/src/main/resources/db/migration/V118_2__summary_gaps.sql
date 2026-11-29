-- Sections the SUMMARIZE stage could not summarise (the model gave no usable summary in its attempts). A gap is a fact
-- about one unit as the stage saw it (input_hash): the chapter above is written around it and a reader samples its
-- passages. The next run of the stage asks for it again (attempts is reset when a run ends); when the unit has a
-- summary, or is no longer a unit, the row is removed. section_id has no foreign key, like section_summary.
CREATE TABLE summary_gap (
    book_id         uuid        NOT NULL REFERENCES book (id) ON DELETE CASCADE,
    section_id      uuid        NOT NULL,
    level           text        NOT NULL CHECK (level IN ('LEAF', 'CHAPTER')),
    title           text        NOT NULL,
    heading_path    text        NOT NULL,
    char_start      bigint      NOT NULL,
    char_end        bigint      NOT NULL,
    text_generation bigint      NOT NULL,
    input_hash      text        NOT NULL,
    attempts        integer     NOT NULL,
    reason          text        NOT NULL,
    updated_at      timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (book_id, section_id)
);
