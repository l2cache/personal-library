-- Step 09 review: owner decision when batch indexing cannot finish, reliable cancellation, batch progress on the card.

-- A stage whose batch indexing could not finish waits for the owner (try the batch again, or finish synchronously).
ALTER TABLE processing_job DROP CONSTRAINT IF EXISTS processing_job_status_check;
ALTER TABLE processing_job ADD CONSTRAINT processing_job_status_check
    CHECK (status IN ('PENDING', 'RUNNING', 'AWAITING_BATCH', 'BATCH_INCOMPLETE', 'DONE', 'FAILED', 'SKIPPED', 'BLOCKED'));

-- CANCEL_PENDING: we asked the vendor to cancel (or could not even ask) and have no terminal answer yet; the poller keeps
-- asking until the vendor confirms an end. Not a state the owning stage waits for.
ALTER TABLE model_batch DROP CONSTRAINT IF EXISTS model_batch_status_check;
ALTER TABLE model_batch ADD CONSTRAINT model_batch_status_check
    CHECK (status IN ('PREPARED', 'SUBMITTED', 'CANCEL_PENDING', 'COMPLETED', 'FAILED', 'CANCELLED', 'LOST'));
DROP INDEX IF EXISTS model_batch_poll_idx;
CREATE INDEX model_batch_poll_idx ON model_batch (next_poll_at)
    WHERE status IN ('PREPARED', 'SUBMITTED', 'CANCEL_PENDING');

-- A batch belongs to a book like its processing jobs do.
ALTER TABLE model_batch ADD CONSTRAINT model_batch_book_fk FOREIGN KEY (book_id) REFERENCES book (id) ON DELETE CASCADE;

-- What the grid card says about a book that waits for a vendor batch: when it was submitted and how far it is.
ALTER TABLE book_card ADD COLUMN batch_submitted_at timestamptz;
ALTER TABLE book_card ADD COLUMN batch_done integer;
ALTER TABLE book_card ADD COLUMN batch_requests integer;
