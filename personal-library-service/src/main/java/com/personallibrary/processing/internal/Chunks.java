package com.personallibrary.processing.internal;

import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import com.personallibrary.shared.BookId;
import com.personallibrary.shared.UuidV7;

import org.springframework.jdbc.core.BatchPreparedStatementSetter;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * The SQL of the {@code chunk} and {@code chunk_set} tables. A new set of chunks replaces the old one in one
 * transaction (the caller's final stage transaction), and a chunk keeps its id, and so its embeddings, while its text
 * is the same: chunks are matched to the old ones by the hash of their text.
 */
final class Chunks {

    private Chunks() {
    }

    /** What a replacement did: chunks that kept their id (and embeddings), new ones and ones that went away. */
    record Replacement(int reused, int added, int removed) {
    }

    /** The settings and sources a set of chunks was made from; {@code null} when the book has none. */
    record SetInfo(long textGeneration, Instant treeBuiltAt, String fingerprint, int chunkCount, long tokenCount,
            Instant builtAt) {
    }

    static SetInfo find(JdbcTemplate t, BookId bookId) {
        return t.query("""
                SELECT text_generation, tree_built_at, fingerprint, chunk_count, token_count, built_at
                FROM chunk_set WHERE book_id = ?""",
                (rs, n) -> new SetInfo(rs.getLong(1), rs.getTimestamp(2).toInstant(), rs.getString(3), rs.getInt(4),
                        rs.getLong(5), rs.getTimestamp(6).toInstant()),
                bookId.value()).stream().findFirst().orElse(null);
    }

    /**
     * Makes {@code planned} the chunks of the book. A planned chunk whose text equals the text of an old one takes
     * over the old id, so the embeddings stay; the old chunks that nothing takes over are deleted (their embeddings go
     * with them); the others are inserted. The caller holds the stage's final transaction.
     */
    static Replacement replace(JdbcTemplate t, BookId bookId, long textGeneration, Instant treeBuiltAt,
            String fingerprint, List<PlannedChunk> planned) {
        Map<String, Deque<UUID>> old = new HashMap<>();
        t.query("SELECT id, text_hash FROM chunk WHERE book_id = ? ORDER BY ordinal", rs -> {
            old.computeIfAbsent(rs.getString(2), k -> new ArrayDeque<>()).add(rs.getObject(1, UUID.class));
        }, bookId.value());
        int oldCount = old.values().stream().mapToInt(Deque::size).sum();

        List<UUID> ids = new ArrayList<>(planned.size());
        Set<UUID> reusedIds = new HashSet<>();
        for (PlannedChunk chunk : planned) {
            Deque<UUID> candidates = old.get(chunk.textHash());
            UUID id = candidates == null ? null : candidates.pollFirst();
            if (id != null) {
                reusedIds.add(id);
            }
            ids.add(id != null ? id : UuidV7.generate());
        }
        List<UUID> gone = new ArrayList<>();
        old.values().forEach(gone::addAll);
        if (!gone.isEmpty()) {
            t.update("DELETE FROM chunk WHERE id = ANY (?)", ps -> ps.setArray(1,
                    ps.getConnection().createArrayOf("uuid", gone.toArray())));
        }
        List<Integer> updates = new ArrayList<>();
        List<Integer> inserts = new ArrayList<>();
        for (int i = 0; i < planned.size(); i++) {
            (reusedIds.contains(ids.get(i)) ? updates : inserts).add(i);
        }
        t.batchUpdate("""
                UPDATE chunk SET ordinal = ?, section_id = ?, section_kind = ?, section_title = ?, heading_path = ?,
                    char_start = ?, core_start = ?, char_end = ?, page_start = ?, page_end = ?, label_start = ?,
                    label_end = ?, token_count = ?
                WHERE id = ?""", new BatchPreparedStatementSetter() {
            @Override
            public void setValues(PreparedStatement ps, int n) throws SQLException {
                int i = updates.get(n);
                PlannedChunk c = planned.get(i);
                ps.setInt(1, c.ordinal());
                ps.setObject(2, c.sectionId());
                ps.setString(3, c.sectionKind().name());
                ps.setString(4, c.sectionTitle());
                ps.setString(5, c.headingPath());
                ps.setLong(6, c.charStart());
                ps.setLong(7, c.coreStart());
                ps.setLong(8, c.charEnd());
                ps.setInt(9, c.pageStart());
                ps.setInt(10, c.pageEnd());
                ps.setString(11, c.labelStart());
                ps.setString(12, c.labelEnd());
                ps.setInt(13, c.tokens());
                ps.setObject(14, ids.get(i));
            }

            @Override
            public int getBatchSize() {
                return updates.size();
            }
        });
        t.batchUpdate("""
                INSERT INTO chunk (id, book_id, ordinal, section_id, section_kind, section_title, heading_path,
                                   char_start, core_start, char_end, page_start, page_end, label_start, label_end,
                                   token_count, text, text_hash)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""", new BatchPreparedStatementSetter() {
            @Override
            public void setValues(PreparedStatement ps, int n) throws SQLException {
                int i = inserts.get(n);
                PlannedChunk c = planned.get(i);
                ps.setObject(1, ids.get(i));
                ps.setObject(2, bookId.value());
                ps.setInt(3, c.ordinal());
                ps.setObject(4, c.sectionId());
                ps.setString(5, c.sectionKind().name());
                ps.setString(6, c.sectionTitle());
                ps.setString(7, c.headingPath());
                ps.setLong(8, c.charStart());
                ps.setLong(9, c.coreStart());
                ps.setLong(10, c.charEnd());
                ps.setInt(11, c.pageStart());
                ps.setInt(12, c.pageEnd());
                ps.setString(13, c.labelStart());
                ps.setString(14, c.labelEnd());
                ps.setInt(15, c.tokens());
                ps.setString(16, c.text());
                ps.setString(17, c.textHash());
            }

            @Override
            public int getBatchSize() {
                return inserts.size();
            }
        });
        long tokens = planned.stream().mapToLong(PlannedChunk::tokens).sum();
        t.update("""
                INSERT INTO chunk_set (book_id, text_generation, tree_built_at, fingerprint, chunk_count, token_count,
                                       built_at)
                VALUES (?, ?, ?, ?, ?, ?, now())
                ON CONFLICT (book_id) DO UPDATE SET text_generation = EXCLUDED.text_generation,
                    tree_built_at = EXCLUDED.tree_built_at, fingerprint = EXCLUDED.fingerprint,
                    chunk_count = EXCLUDED.chunk_count, token_count = EXCLUDED.token_count, built_at = now()""",
                bookId.value(), textGeneration, Timestamp.from(treeBuiltAt), fingerprint, planned.size(), tokens);
        return new Replacement(reusedIds.size(), inserts.size(), oldCount - reusedIds.size());
    }
}
