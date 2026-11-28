package com.personallibrary.retrieval;

import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;

/** Seeds books, chunks and embeddings straight into the tables, in a space of the test's own. */
public final class SeededPassages {

    private SeededPassages() {
    }

    /** Registers an inactive space with its partial HNSW index, as {@code EmbeddingSpaces} does. */
    public static int space(JdbcTemplate jdbc, String key, int dimensions) {
        int id = jdbc.queryForObject("""
                INSERT INTO embedding_space (key, vendor, model, dimensions, status)
                VALUES (?, 'test', ?, ?, 'INACTIVE') RETURNING id""", Integer.class, key, key, dimensions);
        jdbc.execute("CREATE INDEX chunk_embedding_hnsw_" + id + " ON chunk_embedding USING hnsw ((embedding::vector("
                + dimensions + ")) vector_cosine_ops) WHERE space_id = " + id);
        return id;
    }

    public static UUID book(JdbcTemplate jdbc) {
        UUID blob = UUID.randomUUID();
        UUID book = UUID.randomUUID();
        String hash = blob.toString().replace("-", "") + blob.toString().replace("-", "");
        jdbc.update("INSERT INTO pdf_blob (id, oid, size_bytes, sha256) VALUES (?, lo_create(0), 10, ?)", blob, hash);
        jdbc.update("""
                INSERT INTO book (id, pdf_blob_id, original_filename, page_count, title, title_source, identification_state,
                                  catalog_ready_at)
                VALUES (?, ?, 'seed.pdf', 10, 'Seed', 'USER', 'SUPPLIED', now())""",
                book, blob);
        return book;
    }

    /**
     * A chunk of a book; {@code vector} is the text form {@code [1,0,0]}. The core of chunk n is
     * {@code n*100 .. n*100+100}.
     */
    public static UUID chunk(JdbcTemplate jdbc, UUID book, int ordinal, String kind, String text, int spaceId,
            String vector) {
        UUID id = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO chunk (id, book_id, ordinal, section_id, section_kind, section_title, heading_path,
                    char_start, core_start, char_end, page_start, page_end, token_count, text, text_hash)
                VALUES (?, ?, ?, ?, ?, 'Title', 'Title', ?, ?, ?, 1, 1, 10, ?, ?)""", id, book, ordinal,
                UUID.randomUUID(), kind, ordinal * 100L, ordinal * 100L, ordinal * 100L + 100, text,
                id.toString());
        if (vector != null) {
            jdbc.update("INSERT INTO chunk_embedding (chunk_id, space_id, book_id, embedding) VALUES (?, ?, ?, CAST(? AS vector))",
                    id, spaceId, book, vector);
        }
        return id;
    }

    /** Marks the book's set and its state in the space: ready when {@code ready}. */
    public static void state(JdbcTemplate jdbc, UUID book, int spaceId, long generation, boolean ready) {
        int total = jdbc.queryForObject("SELECT count(*) FROM chunk WHERE book_id = ?", Integer.class, book);
        jdbc.update("""
                INSERT INTO chunk_set (book_id, text_generation, tree_built_at, fingerprint, chunk_count, token_count)
                VALUES (?, ?, now(), 'seed', ?, 0)""", book, generation, total);
        jdbc.update("""
                INSERT INTO book_embedding_state (book_id, space_id, embedded_chunks, total_chunks, ready_at)
                VALUES (?, ?, ?, ?, CASE WHEN ? THEN now() END)""", book, spaceId, ready ? total : 0, total, ready);
    }
}
