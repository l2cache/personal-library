-- Parts of the book left unread because it has more parts than the extraction reads, and how many parts it was cut into,
-- when the book became ready for discovery (gaps are the parts that could not be read).
ALTER TABLE book_discovery_readiness ADD COLUMN skipped integer NOT NULL DEFAULT 0;
ALTER TABLE book_discovery_readiness ADD COLUMN parts integer NOT NULL DEFAULT 0;
