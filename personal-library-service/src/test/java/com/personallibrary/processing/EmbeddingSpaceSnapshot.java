package com.personallibrary.processing;

import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import org.springframework.jdbc.core.JdbcTemplate;

/**
 * The rows of {@code embedding_space} as a test found them, so that a test that registers or activates spaces leaves the
 * shared database as it was: spaces it added are dropped with their index, the others get their status back.
 */
public final class EmbeddingSpaceSnapshot {

    private final JdbcTemplate jdbc;
    private final Map<String, String> statuses;

    public EmbeddingSpaceSnapshot(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
        this.statuses = jdbc.queryForList("SELECT key, status FROM embedding_space").stream()
                .collect(Collectors.toMap(row -> (String) row.get("key"), row -> (String) row.get("status")));
    }

    public void restore() {
        List<Map<String, Object>> now = jdbc.queryForList("SELECT id, key FROM embedding_space");
        jdbc.update("UPDATE embedding_space SET status = 'INACTIVE', fell_back_from = NULL, backfill_problem = NULL");
        for (Map<String, Object> row : now) {
            String key = (String) row.get("key");
            if (!statuses.containsKey(key)) {
                int id = ((Number) row.get("id")).intValue();
                jdbc.execute("DROP INDEX IF EXISTS chunk_embedding_hnsw_" + id);
                jdbc.update("DELETE FROM embedding_space WHERE id = ?", id);
            }
        }
        statuses.forEach((key, status) -> jdbc.update("UPDATE embedding_space SET status = ? WHERE key = ?", status,
                key));
    }
}
