-- A space may have up to 4000 dimensions: above 2000 its HNSW index is built on the column cast to halfvec (pgvector's
-- limit for halfvec), below on vector as before. The existing spaces and their indexes are not touched.
ALTER TABLE embedding_space DROP CONSTRAINT embedding_space_dimensions_check;
ALTER TABLE embedding_space ADD CONSTRAINT embedding_space_dimensions_check CHECK (dimensions BETWEEN 2 AND 4000);
