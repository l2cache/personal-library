-- When a pending job became runnable (all its predecessors finished), kept by the engine after every state change of
-- the book. The claim promotes an enrichment job that has been runnable for enrichment-max-wait; a job still waiting
-- for a predecessor has no value. Jobs that are active now count from this migration, so nothing is promoted by it.
ALTER TABLE processing_job ADD COLUMN runnable_since timestamptz;
UPDATE processing_job SET runnable_since = now() WHERE status = 'PENDING';
