-- Step 09: batch indexing. The durable state of vendor batches (Anthropic Message Batches, OpenAI and Voyage batch APIs)
-- and of every request in them, so that a batch submitted before a restart or a recreation of the containers is picked up
-- afterwards and a paid batch is never lost.

-- One row per vendor batch. A row is written (PREPARED) BEFORE the vendor is called: its id is the marker that goes into
-- the vendor request (custom ids and, where the vendor has it, batch metadata), so a submit whose answer was lost can be
-- found again by listing the vendor's batches. Status:
--   PREPARED   intent stored, the vendor did not (yet) confirm the submit
--   SUBMITTED  the vendor holds it; polled until it ends
--   COMPLETED  the vendor ended it (also with expired or cancelled requests) and every result is stored
--   FAILED     the vendor refused it, or it vanished at the vendor
--   CANCELLED  we gave it up (the owner switched the book to synchronous indexing)
--   LOST       it was never found at the vendor after the reconciliation horizon
-- A settled batch (not PREPARED/SUBMITTED) is consumed by its stage once; consumed_at says when.
CREATE TABLE model_batch (
    id                  uuid PRIMARY KEY,
    vendor              text        NOT NULL,
    kind                text        NOT NULL CHECK (kind IN ('GENERATION', 'EMBEDDING')),
    model               text        NOT NULL,
    book_id             uuid        NOT NULL,
    stage               text        NOT NULL,
    trace_id            uuid,
    status              text        NOT NULL
        CHECK (status IN ('PREPARED', 'SUBMITTED', 'COMPLETED', 'FAILED', 'CANCELLED', 'LOST')),
    vendor_batch_id     text,
    vendor_state        text,
    request_count       integer     NOT NULL,
    input_bytes         bigint      NOT NULL DEFAULT 0,
    done_count          integer     NOT NULL DEFAULT 0,
    failed_count        integer     NOT NULL DEFAULT 0,
    prepared_at         timestamptz NOT NULL DEFAULT now(),
    submitted_at        timestamptz,
    expires_at          timestamptz,
    last_polled_at      timestamptz,
    next_poll_at        timestamptz NOT NULL DEFAULT now(),
    poll_count          integer     NOT NULL DEFAULT 0,
    poll_error          text,
    cancel_requested_at timestamptz,
    settled_at          timestamptz,
    consumed_at         timestamptz,
    error               text
);

CREATE INDEX model_batch_owner_idx ON model_batch (book_id, stage);
-- The poller's index: only the batches that still change.
CREATE INDEX model_batch_poll_idx ON model_batch (next_poll_at) WHERE status IN ('PREPARED', 'SUBMITTED');
CREATE UNIQUE INDEX model_batch_vendor_idx ON model_batch (vendor, vendor_batch_id) WHERE vendor_batch_id IS NOT NULL;

-- One row per request of a batch. custom_id is what the vendor echoes back (marker + sequence); work_key is the
-- caller's own correlation (what the stage asked for); refs are the things the request is about (chunk ids).
-- result holds the answer until the stage has consumed it (then it is cleared): a generation answer as JSON, embedding
-- vectors as base64 of big-endian float32.
CREATE TABLE model_batch_item (
    batch_id      uuid    NOT NULL REFERENCES model_batch (id) ON DELETE CASCADE,
    custom_id     text    NOT NULL,
    seq           integer NOT NULL,
    work_key      text    NOT NULL,
    refs          text[]  NOT NULL DEFAULT ARRAY[]::text[],
    output_schema text,
    status        text    NOT NULL DEFAULT 'PENDING'
        CHECK (status IN ('PENDING', 'SUCCEEDED', 'INVALID', 'ERRORED', 'EXPIRED', 'CANCELED')),
    error_code    text,
    error         text,
    result        jsonb,
    llm_call_id   uuid,
    PRIMARY KEY (batch_id, custom_id)
);

-- Batch rounds a job has used (a round = one set of batches submitted for it); failed or expired requests are submitted
-- again until the limit, then the stage finishes them synchronously. Reset whenever the job is queued afresh.
ALTER TABLE processing_job ADD COLUMN batch_rounds integer NOT NULL DEFAULT 0;

CREATE INDEX llm_call_batch_idx ON llm_call (model_batch_id) WHERE model_batch_id IS NOT NULL;
