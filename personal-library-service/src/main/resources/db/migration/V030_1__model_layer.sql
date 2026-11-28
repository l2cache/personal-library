-- Model layer: prompt revisions and the call log of every model request.

CREATE TABLE prompt_revision (
    id            uuid PRIMARY KEY,
    prompt_id     text        NOT NULL,
    version       integer     NOT NULL,
    sha256        text        NOT NULL,
    frontmatter   jsonb       NOT NULL,
    body          text        NOT NULL,
    first_seen_at timestamptz NOT NULL DEFAULT now(),
    UNIQUE (prompt_id, sha256)
);

CREATE TABLE llm_call (
    id                 uuid PRIMARY KEY,
    trace_id           uuid        NOT NULL,
    parent_call_id     uuid,
    purpose            text        NOT NULL,
    role               text        NOT NULL,
    prompt_revision_id uuid REFERENCES prompt_revision (id),
    prompt_id          text,
    prompt_version     integer,
    vendor_requested   text        NOT NULL,
    model_requested    text        NOT NULL,
    vendor             text        NOT NULL,
    model              text        NOT NULL,
    mode               text        NOT NULL,
    parameters         jsonb       NOT NULL DEFAULT '{}',
    request            jsonb       NOT NULL DEFAULT '{}',
    response           jsonb,
    result             jsonb,
    response_text      text,
    status             text        NOT NULL,
    error              text,
    input_tokens       integer,
    output_tokens      integer,
    cache_read_tokens  integer,
    cache_write_tokens integer,
    reasoning_tokens   integer,
    latency_ms         bigint,
    model_batch_id     uuid,
    batch_custom_id    text,
    book_id            uuid,
    conversation_id    uuid,
    message_id         uuid,
    started_at         timestamptz NOT NULL,
    finished_at        timestamptz
);

CREATE INDEX llm_call_trace_idx ON llm_call (trace_id);
CREATE INDEX llm_call_book_idx ON llm_call (book_id) WHERE book_id IS NOT NULL;
CREATE INDEX llm_call_message_idx ON llm_call (message_id) WHERE message_id IS NOT NULL;
CREATE INDEX llm_call_started_idx ON llm_call (started_at DESC);
