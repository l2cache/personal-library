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

    public Optional<SectionTree> find(BookId bookId) {
        List<Section> rows = new ArrayList<>();
        List<String> sources = new ArrayList<>();
        jdbc.query("""
                SELECT id, parent_id, ordinal, level, kind, kind_basis, title, printed_page_label, pdf_page_start,
                       pdf_page_end, char_start, char_end, page_basis, source
                FROM section WHERE book_id = ? ORDER BY ordinal""", rs -> {
                    rows.add(new Section(rs.getObject("id", UUID.class), rs.getObject("parent_id", UUID.class),
                            rs.getInt("ordinal"), rs.getInt("level"), Kind.valueOf(rs.getString("kind")),
                            KindBasis.valueOf(rs.getString("kind_basis")), rs.getString("title"),
                            rs.getString("printed_page_label"), (Integer) rs.getObject("pdf_page_start"),
                            (Integer) rs.getObject("pdf_page_end"), (Long) rs.getObject("char_start"),
                            (Long) rs.getObject("char_end"), PageBasis.valueOf(rs.getString("page_basis"))));
                    sources.add(rs.getString("source"));
                }, bookId.value());
        if (rows.isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(new SectionTree(SectionTree.Source.valueOf(sources.get(0)), rows));
    }

    /** One section to store; {@code parent} is the position in the list of its parent, or -1. */
    record Row(int parent, int level, Kind kind, KindBasis kindBasis, String title, String printedPageLabel,
            Integer pdfPageStart, Integer pdfPageEnd, Long charStart, Long charEnd, PageBasis pageBasis) {
    }

    /** Replaces the tree of the book, through the template of the caller's fenced transaction. */
    static void replace(JdbcTemplate t, BookId bookId, SectionTree.Source source, List<Row> rows) {
        t.update("DELETE FROM section WHERE book_id = ?", bookId.value());
        List<UUID> ids = new ArrayList<>();
        for (int i = 0; i < rows.size(); i++) {
            ids.add(com.personallibrary.shared.UuidV7.generate());
        }
        t.batchUpdate("""
                INSERT INTO section (id, book_id, parent_id, ordinal, level, kind, kind_basis, title, printed_page_label,
                                     pdf_page_start, pdf_page_end, char_start, char_end, source, page_basis)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""", new BatchPreparedStatementSetter() {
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
            }

            @Override
            public int getBatchSize() {
                return rows.size();
            }
        });
    }
}
