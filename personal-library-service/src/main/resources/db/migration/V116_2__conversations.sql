-- Step 13: conversations with grounded answers and citations.
--
-- A conversation is a tree of messages: every message names its parent, the conversation names the active leaf. A
-- question is a USER message with an ASSISTANT child that holds the answer, the snapshot of the settings it was made
-- with (the scope resolved to the books it consulted, grounding, model, retrieval) and what the retrieval reported.
CREATE TABLE conversation (
    id                     uuid PRIMARY KEY,
    title                  text,
    -- ConversationSettings (version 1): scope, grounding, model selection, retrieval settings
    settings               jsonb       NOT NULL,
    active_leaf_message_id uuid,
    created_at             timestamptz NOT NULL DEFAULT now(),
    updated_at             timestamptz NOT NULL DEFAULT now()
);

CREATE INDEX conversation_updated_idx ON conversation (updated_at DESC, id DESC);

CREATE TABLE message (
    id                 uuid PRIMARY KEY,
    conversation_id    uuid        NOT NULL REFERENCES conversation (id) ON DELETE CASCADE,
    parent_id          uuid        REFERENCES message (id) ON DELETE CASCADE,
    role               text        NOT NULL,
    intent             text,
    intent_source      text,
    -- the question, or the answer as the model wrote it after unknown markers were dropped: Markdown with [P3]
    -- markers and <gk>...</gk> spans of general knowledge
    content            text        NOT NULL DEFAULT '',
    structured         jsonb,
    unsupported_claims jsonb       NOT NULL DEFAULT '[]'::jsonb,
    settings_snapshot  jsonb,
    -- what the retrieval reported: outcome, notes, books without evidence, dropped passages, the support check
    report             jsonb,
    status             text        NOT NULL,
    error_code         text,
    error_message      text,
    trace_id           uuid,
    created_at         timestamptz NOT NULL DEFAULT now(),
    completed_at       timestamptz,
    CONSTRAINT message_role_check CHECK (role IN ('USER', 'ASSISTANT')),
    CONSTRAINT message_status_check CHECK (status IN ('STREAMING', 'COMPLETE', 'FAILED', 'CANCELLED'))
);

CREATE INDEX message_conversation_idx ON message (conversation_id, id);
CREATE INDEX message_parent_idx ON message (parent_id);

ALTER TABLE conversation ADD CONSTRAINT conversation_active_leaf_fk
    FOREIGN KEY (active_leaf_message_id) REFERENCES message (id) ON DELETE SET NULL;

-- The labelled passages (P1 ... Pn) the model was given for one answer, as they were: a snapshot, because chunks are
-- replaced when a book is processed again.
CREATE TABLE message_passage (
    message_id uuid             NOT NULL REFERENCES message (id) ON DELETE CASCADE,
    label      text             NOT NULL,
    rank       integer          NOT NULL,
    chunk_id   uuid,
    book_id    uuid             NOT NULL,
    score      double precision NOT NULL,
    passage    jsonb            NOT NULL,
    PRIMARY KEY (message_id, label)
);

-- A citation: everything the owner needs to find the passage again, copied at the time the answer was made, so it
-- stays readable after the book was indexed again, and does not depend on the cache. No foreign key to the book: the
-- snapshot outlives it. The chunk is only a pointer and is cleared when the chunk is replaced.
CREATE TABLE citation (
    id                 uuid PRIMARY KEY,
    message_id         uuid    NOT NULL REFERENCES message (id) ON DELETE CASCADE,
    ordinal            integer NOT NULL,
    label              text    NOT NULL,
    chunk_id           uuid    REFERENCES chunk (id) ON DELETE SET NULL,
    book_id            uuid    NOT NULL,
    section_id         uuid,
    title              text    NOT NULL,
    authors            text[]  NOT NULL DEFAULT ARRAY[]::text[],
    edition            text,
    chapter_title      text,
    section_title      text,
    heading_path       text,
    printed_page_label text,
    printed_page_end   text,
    pdf_page           integer NOT NULL,
    pdf_page_end       integer NOT NULL,
    text_generation    bigint,
    char_start         bigint,
    char_end           bigint,
    claim              text,
    excerpt            text,
    gaps               text[]  NOT NULL DEFAULT ARRAY[]::text[],
    -- highlight rectangles per page, filled when they are computed; null until then
    highlight          jsonb,
    created_at         timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT citation_message_ordinal_key UNIQUE (message_id, ordinal)
);

CREATE INDEX citation_book_idx ON citation (book_id);
