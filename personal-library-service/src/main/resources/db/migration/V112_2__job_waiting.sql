-- A job whose stage waits for an outside service (the embedding vendor is down or rate limiting) goes back to PENDING
-- without using up an attempt; waiting_since is when that began, so the engine can give up after a horizon (the stage
-- then fails with its reason and the retry button). Cleared when the job finishes or is queued again.
ALTER TABLE processing_job ADD COLUMN waiting_since timestamptz;
