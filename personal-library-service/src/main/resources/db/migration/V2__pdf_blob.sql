-- A PDF is stored as a PostgreSQL large object. lo_manage unlinks the large object when its row is updated away
-- or deleted, so rows and objects cannot drift apart.
CREATE TABLE pdf_blob (
    id         uuid PRIMARY KEY,
    oid        oid         NOT NULL,
    size_bytes bigint      NOT NULL CHECK (size_bytes >= 0),
    sha256     char(64)    NOT NULL UNIQUE,
    created_at timestamptz NOT NULL DEFAULT now()
);

CREATE TRIGGER pdf_blob_lo_manage
    BEFORE UPDATE OR DELETE ON pdf_blob
    FOR EACH ROW EXECUTE FUNCTION lo_manage(oid);
