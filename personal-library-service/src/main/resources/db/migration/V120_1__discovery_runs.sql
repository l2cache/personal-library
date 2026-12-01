-- Step 19: discovery runs. A run keeps the question of a discovery query, its input, the result (ranked books, the
-- prerequisites of a topic, what to read next) and the trace of its model calls. The passages a result rests on are
-- citations of the same shape as the citations of a conversation answer, so a citation belongs to a message or to a run.
CREATE TABLE discovery_run (
    id         uuid PRIMARY KEY,
    kind       text        NOT NULL,
    question   text        NOT NULL,
    input      jsonb       NOT NULL,
    result     jsonb       NOT NULL,
    trace_id   uuid,
    created_at timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX discovery_run_created_idx ON discovery_run (created_at DESC, id DESC);

ALTER TABLE citation ALTER COLUMN message_id DROP NOT NULL;
ALTER TABLE citation ADD COLUMN discovery_run_id uuid REFERENCES discovery_run (id) ON DELETE CASCADE;
ALTER TABLE citation ADD CONSTRAINT citation_owner_check CHECK ((message_id IS NULL) <> (discovery_run_id IS NULL));
CREATE UNIQUE INDEX citation_run_ordinal_key ON citation (discovery_run_id, ordinal) WHERE discovery_run_id IS NOT NULL;
