-- How much of a book the extraction could not read when the book became ready for discovery.
ALTER TABLE book_discovery_readiness ADD COLUMN gaps integer NOT NULL DEFAULT 0;

-- When the book a reference was resolved to is deleted, the reference is no longer resolved: it is asked about again
-- when a book that could be the work arrives (the foreign key clears resolved_book_id and this clears the rest).
CREATE FUNCTION work_reference_unresolve() RETURNS trigger AS $$
BEGIN
    IF OLD.resolved_book_id IS NOT NULL AND NEW.resolved_book_id IS NULL AND NEW.resolution = 'RESOLVED' THEN
        NEW.resolution := 'UNDECIDED';
        NEW.confidence := NULL;
        NEW.candidates_hash := NULL;
    END IF;
    RETURN NEW;
END;
$$ LANGUAGE plpgsql;

CREATE TRIGGER work_reference_unresolve BEFORE UPDATE OF resolved_book_id ON work_reference
    FOR EACH ROW EXECUTE FUNCTION work_reference_unresolve();
