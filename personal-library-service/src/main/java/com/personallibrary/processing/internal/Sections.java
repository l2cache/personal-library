package com.personallibrary.processing.internal;

import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Types;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import com.personallibrary.processing.SectionTree;
import com.personallibrary.processing.SectionTree.Kind;
import com.personallibrary.processing.SectionTree.KindBasis;
import com.personallibrary.processing.SectionTree.PageBasis;
import com.personallibrary.processing.SectionTree.Section;
import com.personallibrary.processing.SectionTree.StartBasis;
import com.personallibrary.shared.BookId;

import org.springframework.jdbc.core.BatchPreparedStatementSetter;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/** Reads and replaces the {@code section} rows of a book. */
@Component
public class Sections {

    private final JdbcTemplate jdbc;

    Sections(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * The tree of the book, when it was computed from the text that is active now; empty before the section stage
     * ran and while the text has a newer generation than the tree (the stage runs again then).
     */
    public Optional<SectionTree> find(BookId bookId) {
        List<Section> rows = new ArrayList<>();
        List<Object[]> head = jdbc.query("""
                SELECT t.source, t.text_generation, t.extractor_version
                FROM section_tree t JOIN book_text x ON x.book_id = t.book_id AND x.generation = t.text_generation
                WHERE t.book_id = ?""", (rs, n) -> new Object[] {rs.getString(1), rs.getLong(2), rs.getString(3)},
                bookId.value());
        if (head.isEmpty()) {
            return Optional.empty();
        }
        jdbc.query(SELECT + " WHERE book_id = ? ORDER BY ordinal", rs -> {
            rows.add(row(rs));
        }, bookId.value());
        if (rows.isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(new SectionTree(SectionTree.Source.valueOf((String) head.get(0)[0]),
                (Long) head.get(0)[1], (String) head.get(0)[2], rows));
    }

    /** When the tree of the book was built; it changes with every rebuild, so it identifies the tree generation. */
    public Optional<java.time.Instant> builtAt(BookId bookId) {
        return jdbc.query("SELECT built_at FROM section_tree WHERE book_id = ?",
                (rs, n) -> rs.getTimestamp(1).toInstant(), bookId.value()).stream().findFirst();
    }

    /** The deepest section whose range holds the character; empty when the tree is not current or has none. */
    public Optional<Section> sectionAt(BookId bookId, long charOffset) {
        List<Section> found = jdbc.query(SELECT + " " + """
                 WHERE book_id = ? AND char_start <= ? AND char_end > ?
                   AND EXISTS (SELECT 1 FROM section_tree t JOIN book_text x
                               ON x.book_id = t.book_id AND x.generation = t.text_generation
                               WHERE t.book_id = section.book_id)
                 ORDER BY level DESC, char_start DESC LIMIT 1""", (rs, n) -> row(rs), bookId.value(), charOffset,
                charOffset);
        return found.stream().findFirst();
    }

    private static final String SELECT = """
            SELECT id, parent_id, ordinal, level, kind, kind_basis, title, printed_page_label, pdf_page_start,
                   pdf_page_end, char_start, char_end, page_basis, start_basis FROM section""";

    /**
     * The path from the top level down to each of the sections, in one statement (a recursive walk up the parents):
     * what a citation needs to say where a passage is, for many passages at once. A section that does not exist has no
     * entry.
     */
    public java.util.Map<UUID, List<Section>> paths(java.util.Collection<UUID> sectionIds) {
        java.util.Map<UUID, Section> byId = new java.util.HashMap<>();
        if (sectionIds.isEmpty()) {
            return new java.util.HashMap<>();
        }
        String ids = sectionIds.stream().map(UUID::toString).collect(java.util.stream.Collectors.joining(",", "{", "}"));
        jdbc.query("""
                WITH RECURSIVE up AS (
                    SELECT id, parent_id, ordinal, level, kind, kind_basis, title, printed_page_label, pdf_page_start,
                           pdf_page_end, char_start, char_end, page_basis, start_basis
                    FROM section WHERE id = ANY (CAST(? AS uuid[]))
                  UNION
                    SELECT p.id, p.parent_id, p.ordinal, p.level, p.kind, p.kind_basis, p.title, p.printed_page_label,
                           p.pdf_page_start, p.pdf_page_end, p.char_start, p.char_end, p.page_basis, p.start_basis
                    FROM section p JOIN up ON up.parent_id = p.id)
                SELECT * FROM up""", rs -> {
            Section section = row(rs);
            byId.put(section.id(), section);
        }, ids);
        java.util.Map<UUID, List<Section>> paths = new java.util.HashMap<>();
        for (UUID id : sectionIds) {
            List<Section> path = new ArrayList<>();
            int guard = 0;
            for (Section s = byId.get(id); s != null && guard++ < 64; s = s.parentId() == null ? null : byId.get(s.parentId())) {
                path.add(0, s);
            }
            if (!path.isEmpty()) {
                paths.put(id, path);
            }
        }
        return paths;
    }

    private static Section row(java.sql.ResultSet rs) throws SQLException {
        return new Section(rs.getObject("id", UUID.class), rs.getObject("parent_id", UUID.class),
                rs.getInt("ordinal"), rs.getInt("level"), Kind.valueOf(rs.getString("kind")),
                KindBasis.valueOf(rs.getString("kind_basis")), rs.getString("title"),
                rs.getString("printed_page_label"), (Integer) rs.getObject("pdf_page_start"),
                (Integer) rs.getObject("pdf_page_end"), (Long) rs.getObject("char_start"),
                (Long) rs.getObject("char_end"), PageBasis.valueOf(rs.getString("page_basis")),
                StartBasis.valueOf(rs.getString("start_basis")));
    }

    /** One section to store; {@code parent} is the position in the list of its parent, or -1. */
    record Row(int parent, int level, Kind kind, KindBasis kindBasis, String title, String printedPageLabel,
            Integer pdfPageStart, Integer pdfPageEnd, Long charStart, Long charEnd, PageBasis pageBasis,
            StartBasis startBasis) {
    }

    /** Replaces the tree of the book, through the template of the caller's fenced transaction. */
    static void replace(JdbcTemplate t, BookId bookId, SectionTree.Source source, long textGeneration,
            String extractorVersion, List<Row> rows) {
        t.update("DELETE FROM section WHERE book_id = ?", bookId.value());
        t.update("""
                INSERT INTO section_tree (book_id, text_generation, extractor_version, source, built_at)
                VALUES (?, ?, ?, ?, now())
                ON CONFLICT (book_id) DO UPDATE SET text_generation = EXCLUDED.text_generation,
                    extractor_version = EXCLUDED.extractor_version, source = EXCLUDED.source, built_at = now()""",
                bookId.value(), textGeneration, extractorVersion, source.name());
        List<UUID> ids = new ArrayList<>();
        for (int i = 0; i < rows.size(); i++) {
            ids.add(com.personallibrary.shared.UuidV7.generate());
        }
        t.batchUpdate("""
                INSERT INTO section (id, book_id, parent_id, ordinal, level, kind, kind_basis, title, printed_page_label,
                                     pdf_page_start, pdf_page_end, char_start, char_end, source, page_basis,
                                     start_basis)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""", new BatchPreparedStatementSetter() {
            @Override
            public void setValues(PreparedStatement ps, int i) throws SQLException {
                Row row = rows.get(i);
                ps.setObject(1, ids.get(i));
                ps.setObject(2, bookId.value());
                ps.setObject(3, row.parent() < 0 ? null : ids.get(row.parent()), Types.OTHER);
                ps.setInt(4, i);
                ps.setInt(5, row.level());
                ps.setString(6, row.kind().name());
                ps.setString(7, row.kindBasis().name());
                ps.setString(8, row.title());
                ps.setString(9, row.printedPageLabel());
                ps.setObject(10, row.pdfPageStart(), Types.INTEGER);
                ps.setObject(11, row.pdfPageEnd(), Types.INTEGER);
                ps.setObject(12, row.charStart(), Types.BIGINT);
                ps.setObject(13, row.charEnd(), Types.BIGINT);
                ps.setString(14, source.name());
                ps.setString(15, row.pageBasis().name());
                ps.setString(16, row.startBasis().name());
            }

            @Override
            public int getBatchSize() {
                return rows.size();
            }
        });
    }
}
