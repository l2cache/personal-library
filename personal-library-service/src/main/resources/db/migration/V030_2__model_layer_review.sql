-- Review follow-up of the model layer: activation time of prompt revisions and indexes for the call-log filters.

ALTER TABLE prompt_revision ADD COLUMN last_activated_at timestamptz;
UPDATE prompt_revision SET last_activated_at = first_seen_at;
ALTER TABLE prompt_revision ALTER COLUMN last_activated_at SET NOT NULL;
ALTER TABLE prompt_revision ALTER COLUMN last_activated_at SET DEFAULT now();
CREATE INDEX prompt_revision_activated_idx ON prompt_revision (prompt_id, last_activated_at DESC, id DESC);

-- Keyset pagination orders by (started_at, id) descending; every supported filter gets an index that ends in it.
CREATE INDEX llm_call_page_idx ON llm_call (started_at DESC, id DESC);
CREATE INDEX llm_call_purpose_idx ON llm_call (purpose, started_at DESC, id DESC);
CREATE INDEX llm_call_prompt_idx ON llm_call (prompt_id, started_at DESC, id DESC) WHERE prompt_id IS NOT NULL;
CREATE INDEX llm_call_role_idx ON llm_call (role, started_at DESC, id DESC);
CREATE INDEX llm_call_vendor_idx ON llm_call (vendor, started_at DESC, id DESC);
CREATE INDEX llm_call_model_idx ON llm_call (model, started_at DESC, id DESC);
CREATE INDEX llm_call_status_idx ON llm_call (status, started_at DESC, id DESC);
CREATE INDEX llm_call_conversation_idx ON llm_call (conversation_id, started_at DESC, id DESC)
    WHERE conversation_id IS NOT NULL;
CREATE INDEX llm_call_book_page_idx ON llm_call (book_id, started_at DESC, id DESC) WHERE book_id IS NOT NULL;
CREATE INDEX llm_call_trace_page_idx ON llm_call (trace_id, started_at DESC, id DESC);
