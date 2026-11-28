-- Optimistic-locking column of the Book aggregate (Spring Data JDBC @Version). A null version in the entity means
-- "new", which is how aggregates with application-assigned ids are inserted; stored rows start at 0.
ALTER TABLE book ADD COLUMN version bigint NOT NULL DEFAULT 0;
