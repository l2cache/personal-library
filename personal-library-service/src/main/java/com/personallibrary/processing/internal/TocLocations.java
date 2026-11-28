package com.personallibrary.processing.internal;

import java.util.List;
import java.util.Locale;
import java.util.Optional;

import com.personallibrary.catalog.PageRange;
import com.personallibrary.processing.TocLocation;
import com.personallibrary.processing.TocLocation.Candidate;
import com.personallibrary.shared.BookId;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/** Reads and writes the {@code toc_location} row of a book. */
@Component
public class TocLocations {

    private final JdbcTemplate jdbc;

    TocLocations(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public Optional<TocLocation> find(BookId bookId) {
        List<Object[]> rows = jdbc.query(
                "SELECT source, page_ranges, ambiguous, decision_call_id FROM toc_location WHERE book_id = ?",
                (rs, n) -> new Object[] {rs.getString(1), rs.getString(2), rs.getBoolean(3),
                        rs.getObject(4, java.util.UUID.class)}, bookId.value());
        if (rows.isEmpty()) {
            return Optional.empty();
        }
        Object[] row = rows.get(0);
        List<Candidate> candidates = jdbc.query("""
                SELECT (e.value ->> 'fromPage')::int AS from_page, (e.value ->> 'toPage')::int AS to_page,
                       (e.value ->> 'score')::float8 AS score,
                       (e.value ->> 'entries')::int AS entries, (e.value ->> 'depth')::int AS depth
                FROM toc_location t, jsonb_array_elements(t.candidates) WITH ORDINALITY AS e(value, ord)
                WHERE t.book_id = ? ORDER BY e.ord""",
                (rs, n) -> new Candidate(rs.getInt("from_page"), rs.getInt("to_page"), rs.getDouble("score"),
                        rs.getInt("entries"), rs.getInt("depth")),
                bookId.value());
        return Optional.of(new TocLocation(TocLocation.Source.valueOf((String) row[0]),
                PageRange.parse((String) row[1]), (Boolean) row[2], candidates, (java.util.UUID) row[3]));
    }

    /** Replaces the location of the book, through the template of the caller's fenced transaction. */
    static void save(JdbcTemplate jdbc, BookId bookId, TocLocation.Source source, List<PageRange> ranges, boolean ambiguous,
            List<Candidate> candidates, java.util.UUID decisionCallId) {
        String json = candidates.stream().map(c -> String.format(Locale.ROOT,
                "{\"fromPage\":%d,\"toPage\":%d,\"score\":%s,\"entries\":%d,\"depth\":%d}", c.fromPage(), c.toPage(), c.score(),
                c.entries(), c.depth()))
                .collect(java.util.stream.Collectors.joining(",", "[", "]"));
        Double best = candidates.isEmpty() ? null : candidates.get(0).score();
        jdbc.update("""
                INSERT INTO toc_location (book_id, source, page_ranges, best_score, ambiguous, candidates, decision_call_id)
                VALUES (?, ?, ?, ?, ?, ?::jsonb, ?)
                ON CONFLICT (book_id) DO UPDATE SET source = EXCLUDED.source, page_ranges = EXCLUDED.page_ranges,
                    best_score = EXCLUDED.best_score, ambiguous = EXCLUDED.ambiguous,
                    candidates = EXCLUDED.candidates, decision_call_id = EXCLUDED.decision_call_id,
                    located_at = now()""",
                bookId.value(), source.name(), PageRange.format(ranges), best, ambiguous, json, decisionCallId);
    }
}
